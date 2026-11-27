package com.tftass.app.bridge

import android.content.Context
import android.graphics.Bitmap
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.tftass.app.vision.BoardLayout
import com.tftass.app.vision.BoardRecognizer
import com.tftass.app.vision.ModelInstaller
import com.tftass.app.vision.UnitClassifier
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream

/** Supplies screen frames; implemented by the overlay service while screen capture is on. */
fun interface FrameSource {
    fun grab(): Bitmap?
}

/**
 * Claude Code bridge: a 127.0.0.1-only HTTP server, published through a localhost.run tunnel whose
 * changing URL is announced (HMAC-signed) under a fixed ntfy.sh address. Same design as
 * Claude-Code-Bridge-ADB; commands here read the TFT board recognised by the local model.
 */
object BridgeManager {
    private lateinit var app: Context
    private lateinit var config: BridgeConfig

    private var server: LocalServer? = null
    private var tunnel: Tunnel? = null
    private var pointer: Pointer? = null

    @Volatile var frameSource: FrameSource? = null
    @Volatile private var classifier: UnitClassifier? = null
    @Volatile private var layout: BoardLayout? = null
    @Volatile private var lastState: JSONObject? = null
    private var scanner: Thread? = null

    // UI state (read by Compose)
    var running by mutableStateOf(false); private set
    var tunnelState by mutableStateOf("Đã dừng"); private set
    var tunnelUrl by mutableStateOf<String?>(null); private set
    var pointerState by mutableStateOf("Chưa đăng địa chỉ"); private set
    var modelInfo by mutableStateOf("Chưa có model"); private set
    var layoutInfo by mutableStateOf("Chưa hiệu chỉnh"); private set
    var lastSummary by mutableStateOf<String?>(null); private set

    fun init(ctx: Context) {
        if (::app.isInitialized) return
        app = ctx.applicationContext
        config = BridgeConfig(app)
        reloadModel()
        setLayout(BoardLayout.load(app), persist = false)
        if (config.enabled) start()
    }

    val bridgeId get() = config.bridgeId
    val password get() = config.password
    var autoScan: Boolean
        get() = config.autoScan
        set(v) { config.autoScan = v }

    fun setupBlock(): String = ClaudeSetup.block(config.bridgeId, config.password, tunnelUrl)

    @Synchronized
    fun start() {
        if (running) return
        config.enabled = true
        val srv = LocalServer(config.httpPort, BridgeApi({ config.password }, ::exec)::handle)
        try {
            srv.start()
        } catch (t: Throwable) {
            BridgeLog.err("Không mở được cổng 127.0.0.1:${config.httpPort}: ${Net.describe(t)}")
            return
        }
        server = srv
        val p = Pointer(Pointer.DEFAULT_BASE, { config.bridgeId }, { config.password }) { s ->
            pointerState = s.message
        }
        pointer = p.also { it.start() }
        tunnel = Tunnel(config.httpPort, config.sshKey) { s ->
            tunnelState = s.message
            tunnelUrl = s.url
            p.set(s.url)
            if (s.url != null) BridgeLog.info("Đường hầm: ${s.url}")
        }.also { it.start() }
        startScanner()
        running = true
        BridgeLog.info("Cầu nối đã bật (127.0.0.1:${config.httpPort})")
    }

    @Synchronized
    fun stop() {
        config.enabled = false
        tunnel?.stop(); tunnel = null
        pointer?.stop(); pointer = null
        server?.stop(); server = null
        scanner?.interrupt(); scanner = null
        running = false
        tunnelUrl = null
        tunnelState = "Đã dừng"
        BridgeLog.info("Cầu nối đã tắt")
    }

    fun newPassword() { config.newPassword(); pointer?.refresh() }
    fun newBridgeId() { config.newBridgeId(); pointer?.refresh() }
    /** Network changed (Wi-Fi <-> mobile data): reconnect the tunnel right away. */
    fun kick() = tunnel?.kick()

    // ───────── model / layout ─────────

    fun reloadModel() {
        val old = classifier
        classifier = runCatching { UnitClassifier.load(app) }
            .onFailure { BridgeLog.err("Không nạp được model: ${it.message}") }
            .getOrNull()
        old?.close()
        modelInfo = classifier?.let { "Model ${it.version.ifBlank { "(không tên)" }} · ${it.labels.size} nhãn" } ?: "Chưa có model"
    }

    fun setLayout(l: BoardLayout?, persist: Boolean = true) {
        layout = l
        if (l != null && persist) BoardLayout.save(app, l)
        layoutInfo = if (l == null) "Chưa hiệu chỉnh" else "Đã hiệu chỉnh sàn đấu + sàn chờ"
    }

    val currentLayout get() = layout

    /** Capture + recognise now. Returns the JSON state or throws [NotReady]. */
    fun scanNow(): JSONObject {
        val frame = frameSource?.grab() ?: throw NotReady(BridgeApi.EXIT_NO_CAPTURE, "No screen capture: turn the overlay on in the app.")
        val l = layout ?: throw NotReady(BridgeApi.EXIT_NOT_READY, "Board not calibrated: use \"Hiệu chỉnh\" in the overlay or the calibrate command.")
        val m = classifier ?: throw NotReady(BridgeApi.EXIT_NOT_READY, "No model installed yet: train one (tools/train_classifier.py) and install-model.")
        if (frame.width < frame.height) throw NotReady(BridgeApi.EXIT_NOT_READY, "Screen is portrait; TFT must be in landscape.")
        val s = BoardRecognizer.recognize(frame, l, m)
        lastState = s
        lastSummary = summarize(s)
        return s
    }

    class NotReady(val code: Int, msg: String) : Exception(msg)

    private fun startScanner() {
        scanner = Thread {
            while (!Thread.currentThread().isInterrupted) {
                try { Thread.sleep(SCAN_EVERY_MS) } catch (_: InterruptedException) { break }
                if (!config.autoScan || frameSource == null || classifier == null || layout == null) continue
                runCatching { scanNow() }
            }
        }.apply { isDaemon = true; name = "board-scanner"; start() }
    }

    private fun summarize(s: JSONObject): String {
        fun names(a: JSONArray) = (0 until a.length()).joinToString(", ") { i ->
            val o = a.getJSONObject(i)
            o.getString("unit") + (if (o.has("stars")) "★${o.getInt("stars")}" else "")
        }
        val board = s.getJSONArray("board"); val bench = s.getJSONArray("bench")
        return "Sàn đấu (${board.length()}): ${names(board).ifEmpty { "trống" }}\nSàn chờ (${bench.length()}): ${names(bench).ifEmpty { "trống" }}"
    }

    // ───────── remote commands ─────────

    private fun exec(type: String, cmd: String, @Suppress("UNUSED_PARAMETER") timeoutMs: Long): BridgeApi.Reply {
        BridgeLog.remote(if (cmd.isEmpty() || type == "calibrate") type else "$type ${cmd.take(80)}")
        return try {
            when (type) {
                "ping" -> ok(JSONObject()
                    .put("app", "TFT Assistant")
                    .put("capture", frameSource != null)
                    .put("model", classifier?.let { JSONObject().put("version", it.version).put("labels", JSONArray(it.labels)) })
                    .put("calibrated", layout != null)
                    .put("autoScan", config.autoScan)
                    .put("lastScanTs", lastState?.optLong("ts")))
                "state" -> lastState?.let { ok(it) }
                    ?: BridgeApi.Reply(BridgeApi.EXIT_NOT_READY, "No board state yet; run scan (overlay on, model installed, calibrated).")
                "scan" -> ok(scanNow())
                "screenshot" -> {
                    val frame = frameSource?.grab()
                        ?: return BridgeApi.Reply(BridgeApi.EXIT_NO_CAPTURE, "No screen capture: turn the overlay on in the app.")
                    val edge = cmd.toIntOrNull()?.coerceIn(320, 1568) ?: 960
                    ok(JSONObject().put("w", frame.width).put("h", frame.height).put("jpeg", jpeg(frame, edge, 70)))
                }
                "crops" -> {
                    val frame = frameSource?.grab()
                        ?: return BridgeApi.Reply(BridgeApi.EXIT_NO_CAPTURE, "No screen capture: turn the overlay on in the app.")
                    val l = layout ?: return BridgeApi.Reply(BridgeApi.EXIT_NOT_READY, "Board not calibrated.")
                    val arr = JSONArray()
                    BoardRecognizer.crops(frame, l).forEach { (slot, bmp) ->
                        if (cmd.isEmpty() || cmd == slot.area) {
                            arr.put(JSONObject().put("slot", slot.id).put("jpeg", jpeg(bmp, CROP_EDGE, 85)))
                        }
                    }
                    ok(JSONObject().put("ts", System.currentTimeMillis()).put("crops", arr))
                }
                "layout" -> layout?.let { ok(it.toJson()) } ?: BridgeApi.Reply(BridgeApi.EXIT_NOT_READY, "Not calibrated.")
                "calibrate" -> {
                    val l = BoardLayout.fromJson(JSONObject(cmd))
                    setLayout(l)
                    ok(JSONObject().put("saved", true).put("slots", l.slots().size))
                }
                "install_model" -> {
                    val o = JSONObject(cmd)
                    ModelInstaller.install(
                        app, o.getString("model_url"), o.getString("model_sha256"),
                        o.getString("labels_url"), o.getString("labels_sha256"), o.optString("version"),
                    )
                    reloadModel()
                    classifier?.let { ok(JSONObject().put("installed", true).put("labels", it.labels.size)) }
                        ?: BridgeApi.Reply(BridgeApi.EXIT_NOT_READY, "Model downloaded but failed to load; see log.")
                }
                "auto_scan" -> {
                    config.autoScan = cmd != "off"
                    ok(JSONObject().put("autoScan", config.autoScan))
                }
                "log" -> BridgeApi.Reply(0, BridgeLog.dump().takeLast(16_000))
                else -> BridgeApi.Reply(BridgeApi.EXIT_BAD_REQUEST, "Unknown type '$type'.")
            }
        } catch (e: NotReady) {
            BridgeApi.Reply(e.code, e.message ?: "not ready")
        } catch (t: Throwable) {
            BridgeLog.err("$type: ${Net.describe(t)}")
            BridgeApi.Reply(BridgeApi.EXIT_BAD_REQUEST, Net.describe(t))
        }
    }

    private fun ok(o: JSONObject) = BridgeApi.Reply(0, o.toString())

    private fun jpeg(b: Bitmap, edge: Int, quality: Int): String {
        val longest = maxOf(b.width, b.height)
        val s = if (longest > edge) Bitmap.createScaledBitmap(b, b.width * edge / longest, b.height * edge / longest, true) else b
        val bytes = ByteArrayOutputStream().use { s.compress(Bitmap.CompressFormat.JPEG, quality, it); it.toByteArray() }
        return android.util.Base64.encodeToString(bytes, android.util.Base64.NO_WRAP)
    }

    private const val SCAN_EVERY_MS = 3_000L
    private const val CROP_EDGE = 128
}
