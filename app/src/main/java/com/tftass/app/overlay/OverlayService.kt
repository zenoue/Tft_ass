package com.tftass.app.overlay

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.StyleSpan
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.tftass.app.MainActivity
import com.tftass.app.R
import com.tftass.app.bridge.BridgeManager
import com.tftass.app.bridge.FrameSource
import com.tftass.app.vision.BoardLayout
import com.tftass.app.data.AiException
import com.tftass.app.data.ChatTurn
import com.tftass.app.data.GeminiService
import com.tftass.app.data.Prompts
import com.tftass.app.data.ReplyListener
import com.tftass.app.data.SettingsStore
import com.tftass.app.data.toModelJpegBase64
import java.util.concurrent.Executors
import kotlin.math.abs

/**
 * Foreground service that shows a floating bubble over other apps (the game).
 * Tapping the bubble captures the screen via MediaProjection, sends it to Gemini
 * and shows the advice in a small panel on top of the game.
 */
class OverlayService : Service() {

    private lateinit var wm: WindowManager
    private val main = Handler(Looper.getMainLooper())
    private val captureThread = HandlerThread("capture").apply { start() }
    private val captureHandler = Handler(captureThread.looper)
    private val network = Executors.newSingleThreadExecutor()

    private var projection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var reader: ImageReader? = null
    private var captureW = 0
    private var captureH = 0

    /** Most recent frame; guarded by [frameLock]. */
    private var latestImage: Image? = null
    private val frameLock = Any()

    private var bubble: TextView? = null
    private var bubbleParams: WindowManager.LayoutParams? = null
    private var panel: View? = null
    private var panelText: TextView? = null
    private var busy = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        wm = getSystemService(WINDOW_SERVICE) as WindowManager
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (projection != null) return START_NOT_STICKY

        // Must be in the foreground with the mediaProjection type before getMediaProjection().
        val notification = buildNotification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIF_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        } else {
            startForeground(NOTIF_ID, notification)
        }

        val resultCode = intent?.getIntExtra(EXTRA_RESULT_CODE, 0) ?: 0
        val data: Intent? = if (Build.VERSION.SDK_INT >= 33) {
            intent?.getParcelableExtra(EXTRA_RESULT_DATA, Intent::class.java)
        } else {
            @Suppress("DEPRECATION") intent?.getParcelableExtra(EXTRA_RESULT_DATA)
        }
        if (data == null) {
            stopSelf()
            return START_NOT_STICKY
        }
        val mpm = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        projection = mpm.getMediaProjection(resultCode, data)?.also { mp ->
            mp.registerCallback(object : MediaProjection.Callback() {
                override fun onStop() { main.post { stopSelf() } }
            }, main)
        }
        if (projection == null) {
            stopSelf()
            return START_NOT_STICKY
        }
        startCapture()
        showBubble()
        BridgeManager.frameSource = FrameSource { captureForBridge() }
        isRunning = true
        return START_NOT_STICKY
    }

    // ---------------------------------------------------------------- capture

    private fun screenSize(): Pair<Int, Int> {
        val b = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            wm.currentWindowMetrics.bounds.let { it.width() to it.height() }
        } else {
            val dm = resources.displayMetrics
            dm.widthPixels to dm.heightPixels
        }
        return b
    }

    private fun startCapture() {
        val (w, h) = screenSize()
        captureW = w; captureH = h
        val r = newReader(w, h)
        virtualDisplay = projection?.createVirtualDisplay(
            "tft-capture", w, h, resources.displayMetrics.densityDpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, r.surface, null, captureHandler,
        )
    }

    @SuppressLint("WrongConstant")
    private fun newReader(w: Int, h: Int): ImageReader {
        val r = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 3)
        r.setOnImageAvailableListener({ rd ->
            val img = runCatching { rd.acquireLatestImage() }.getOrNull() ?: return@setOnImageAvailableListener
            synchronized(frameLock) {
                latestImage?.close()
                latestImage = img
            }
        }, captureHandler)
        reader = r
        return r
    }

    /** Frame for the bridge / local model (called from background threads; the bubble is not hidden). */
    private fun captureForBridge(): Bitmap? {
        val resized = synchronized(sizeLock) { ensureCaptureSize() }
        if (resized) Thread.sleep(600)
        return grabFrame()
    }

    private val sizeLock = Any()

    /** Re-creates the capture surface when the screen rotated (the game is landscape). */
    private fun ensureCaptureSize(): Boolean {
        val (w, h) = screenSize()
        if (w == captureW && h == captureH) return false
        val old = reader
        synchronized(frameLock) { latestImage?.close(); latestImage = null }
        val r = newReader(w, h)
        virtualDisplay?.resize(w, h, resources.displayMetrics.densityDpi)
        virtualDisplay?.surface = r.surface
        old?.close()
        captureW = w; captureH = h
        return true
    }

    private fun grabFrame(): Bitmap? = synchronized(frameLock) {
        val img = latestImage ?: return null
        val plane = img.planes[0]
        val pixelStride = plane.pixelStride
        val rowPadding = plane.rowStride - pixelStride * img.width
        val padded = Bitmap.createBitmap(img.width + rowPadding / pixelStride, img.height, Bitmap.Config.ARGB_8888)
        padded.copyPixelsFromBuffer(plane.buffer.rewind())
        Bitmap.createBitmap(padded, 0, 0, img.width, img.height)
    }

    // ---------------------------------------------------------------- analyse

    private fun analyse() {
        if (busy) return
        busy = true
        bubble?.visibility = View.INVISIBLE
        panel?.visibility = View.INVISIBLE
        val delay = if (synchronized(sizeLock) { ensureCaptureSize() }) 600L else 300L
        // Wait so the hidden bubble/panel are gone from the captured frame.
        main.postDelayed({
            val bitmap = grabFrame()
            bubble?.visibility = View.VISIBLE
            if (bitmap == null) {
                busy = false
                showPanel("Chưa lấy được hình màn hình. Thử lại sau giây lát.")
                return@postDelayed
            }
            showPanel("")
            setStatus("Đang phân tích…")
            network.execute { runGemini(bitmap) }
        }, delay)
    }

    private fun runGemini(bitmap: Bitmap) {
        val settings = SettingsStore(this).load()
        val sb = StringBuilder()
        try {
            val image = bitmap.toModelJpegBase64()
            GeminiService(settings).reply(
                listOf(ChatTurn(fromUser = true, text = Prompts.OVERLAY_QUESTION, imageBase64 = image)),
                overlay = true,
                listener = object : ReplyListener {
                    override fun onText(delta: String) {
                        sb.append(delta)
                        val snapshot = sb.toString()
                        main.post { panelText?.text = markdownToSpanned(snapshot) }
                    }
                    override fun onStatus(status: String?) {
                        main.post { if (sb.isEmpty() && status != null) setStatus(status) }
                    }
                },
            )
        } catch (e: AiException) {
            main.post { panelText?.text = e.message }
        } catch (e: Exception) {
            main.post { panelText?.text = "Lỗi: ${e.message}" }
        } finally {
            main.post { busy = false }
        }
    }

    private fun setStatus(s: String) {
        panelText?.text = s
    }

    /** Recognise board + bench with the on-device model (no network). */
    private fun localScan() {
        if (busy) return
        busy = true
        showPanel("Đang nhận diện bằng model trên máy…")
        network.execute {
            val text = try {
                BridgeManager.scanNow()
                BridgeManager.lastSummary ?: ""
            } catch (e: BridgeManager.NotReady) {
                when (e.code) {
                    com.tftass.app.bridge.BridgeApi.EXIT_NO_CAPTURE -> "Chưa có hình màn hình."
                    else -> if (BridgeManager.currentLayout == null) "Chưa hiệu chỉnh: bấm \"Hiệu chỉnh\" và chạm theo hướng dẫn."
                    else "Chưa có model nhận diện. Xem hướng dẫn huấn luyện trong app (Cài đặt → Cầu nối Claude Code)."
                }
            } catch (e: Exception) {
                "Lỗi: ${e.message}"
            }
            main.post { panelText?.text = text; busy = false }
        }
    }

    // ---------------------------------------------------------------- calibration

    private var calibration: View? = null

    private fun startCalibration() {
        if (calibration != null) return
        bubble?.visibility = View.GONE
        panel?.visibility = View.GONE
        val root = android.widget.FrameLayout(this)
        val hint = TextView(this).apply {
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setPadding(dp(12), dp(8), dp(12), dp(8))
            background = GradientDrawable().apply { cornerRadius = dp(10).toFloat(); setColor(Color.argb(200, 14, 20, 32)) }
        }
        val view = CalibrationView(this, ::screenSize) { hint.text = it }
        root.addView(view, android.widget.FrameLayout.LayoutParams(-1, -1))
        root.addView(hint, android.widget.FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply { topMargin = dp(8) })
        val buttons = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        buttons.addView(smallButton("Huỷ") { endCalibration() })
        buttons.addView(smallButton("Lùi") { view.undo() })
        buttons.addView(smallButton("Lưu") {
            val l = view.preview
            if (l == null) {
                hint.text = "Chưa đủ ${BoardLayout.CALIBRATION_POINTS} điểm. " + view.instruction()
            } else {
                BridgeManager.setLayout(l)
                endCalibration()
                showPanel("Đã lưu hiệu chỉnh. Bấm \"Bàn cờ\" để thử nhận diện.")
            }
        })
        root.addView(buttons, android.widget.FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { bottomMargin = dp(8) })

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT, overlayType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
        wm.addView(root, params)
        calibration = root
    }

    private fun endCalibration() {
        calibration?.let { runCatching { wm.removeView(it) } }
        calibration = null
        bubble?.visibility = View.VISIBLE
    }

    // ---------------------------------------------------------------- views

    private fun overlayType() = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
    } else {
        @Suppress("DEPRECATION") WindowManager.LayoutParams.TYPE_PHONE
    }

    private fun dp(v: Int) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics).toInt()

    @SuppressLint("ClickableViewAccessibility")
    private fun showBubble() {
        val size = dp(52)
        val view = TextView(this).apply {
            text = "TFT"
            gravity = Gravity.CENTER
            setTextColor(NAVY)
            typeface = Typeface.DEFAULT_BOLD
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(GOLD)
                setStroke(dp(2), NAVY)
            }
            alpha = 0.9f
        }
        val params = WindowManager.LayoutParams(
            size, size, overlayType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = dp(8); y = dp(120)
        }

        var downX = 0f; var downY = 0f; var startX = 0; var startY = 0; var moved = false
        var longFired = false
        val longPress = Runnable { longFired = true; stopSelf() }
        view.setOnTouchListener { v, e ->
            when (e.action) {
                MotionEvent.ACTION_DOWN -> {
                    downX = e.rawX; downY = e.rawY; startX = params.x; startY = params.y; moved = false; longFired = false
                    main.postDelayed(longPress, 900)
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = e.rawX - downX; val dy = e.rawY - downY
                    if (abs(dx) > dp(6) || abs(dy) > dp(6)) {
                        moved = true
                        main.removeCallbacks(longPress)
                    }
                    if (moved) {
                        params.x = startX + dx.toInt(); params.y = startY + dy.toInt()
                        wm.updateViewLayout(v, params)
                    }
                }
                MotionEvent.ACTION_UP -> {
                    main.removeCallbacks(longPress)
                    if (!moved && !longFired) analyse()
                }
                MotionEvent.ACTION_CANCEL -> main.removeCallbacks(longPress)
            }
            true
        }
        wm.addView(view, params)
        bubble = view
        bubbleParams = params
    }

    private fun showPanel(text: CharSequence) {
        if (panel == null) createPanel()
        panel?.visibility = View.VISIBLE
        panelText?.text = text
    }

    private fun createPanel() {
        val (w, h) = screenSize()
        val landscape = w > h
        val panelW = if (landscape) (w * 0.38f).toInt() else w - dp(24)
        val panelH = if (landscape) h - dp(24) else (h * 0.45f).toInt()

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(10), dp(8), dp(10), dp(8))
            background = GradientDrawable().apply {
                cornerRadius = dp(12).toFloat()
                setColor(Color.argb(225, 14, 20, 32))
                setStroke(dp(1), GOLD)
            }
        }
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        header.addView(TextView(this).apply {
            text = getString(R.string.app_name)
            setTextColor(GOLD)
            typeface = Typeface.DEFAULT_BOLD
        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        header.addView(smallButton("Gemini") { analyse() })
        header.addView(smallButton("Bàn cờ") { localScan() })
        header.addView(smallButton("Hiệu chỉnh") { startCalibration() })
        header.addView(smallButton("Ẩn") { panel?.visibility = View.GONE })
        root.addView(header)

        val text = TextView(this).apply {
            setTextColor(Color.rgb(232, 230, 227))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setLineSpacing(0f, 1.1f)
            setTextIsSelectable(false)
        }
        val scroll = ScrollView(this).apply { addView(text) }
        root.addView(scroll, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))

        val params = WindowManager.LayoutParams(
            panelW, panelH, overlayType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = if (landscape) Gravity.TOP or Gravity.END else Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            x = dp(12); y = dp(12)
        }
        wm.addView(root, params)
        panel = root
        panelText = text
    }

    private fun smallButton(label: String, onClick: () -> Unit) = Button(this).apply {
        text = label
        isAllCaps = false
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        setTextColor(NAVY)
        minHeight = 0; minimumHeight = 0; minWidth = 0; minimumWidth = 0
        setPadding(dp(8), dp(4), dp(8), dp(4))
        background = GradientDrawable().apply { cornerRadius = dp(8).toFloat(); setColor(GOLD) }
        setOnClickListener { onClick() }
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT,
        ).apply { marginStart = dp(4) }
    }

    // ---------------------------------------------------------------- lifecycle

    private fun buildNotification(): Notification {
        val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL, "Overlay TFT", NotificationManager.IMPORTANCE_LOW)
            )
        }
        val flags = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        val stop = PendingIntent.getService(this, 1, Intent(this, OverlayService::class.java).setAction(ACTION_STOP), flags)
        val open = PendingIntent.getActivity(this, 2, Intent(this, MainActivity::class.java), flags)
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, CHANNEL)
        } else {
            @Suppress("DEPRECATION") Notification.Builder(this)
        }
        return builder
            .setSmallIcon(R.drawable.ic_launcher)
            .setContentTitle("TFT Trợ Lý đang chạy overlay")
            .setContentText("Chạm bong bóng để phân tích màn hình. Giữ lâu để tắt.")
            .setContentIntent(open)
            .addAction(Notification.Action.Builder(null, "Tắt overlay", stop).build())
            .setOngoing(true)
            .build()
    }

    override fun onDestroy() {
        isRunning = false
        BridgeManager.frameSource = null
        listOf(bubble, panel, calibration).forEach { v -> v?.let { runCatching { wm.removeView(it) } } }
        bubble = null; panel = null
        virtualDisplay?.release()
        synchronized(frameLock) { latestImage?.close(); latestImage = null }
        reader?.close()
        projection?.stop()
        projection = null
        network.shutdownNow()
        captureThread.quitSafely()
        super.onDestroy()
    }

    companion object {
        const val EXTRA_RESULT_CODE = "result_code"
        const val EXTRA_RESULT_DATA = "result_data"
        const val ACTION_STOP = "com.tftass.app.STOP_OVERLAY"
        private const val CHANNEL = "overlay"
        private const val NOTIF_ID = 42
        private val GOLD = Color.rgb(200, 170, 110)
        private val NAVY = Color.rgb(14, 20, 32)

        @Volatile var isRunning = false
            private set

        fun start(context: Context, resultCode: Int, data: Intent) {
            val i = Intent(context, OverlayService::class.java)
                .putExtra(EXTRA_RESULT_CODE, resultCode)
                .putExtra(EXTRA_RESULT_DATA, data)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) context.startForegroundService(i) else context.startService(i)
        }

        fun stop(context: Context) {
            context.startService(Intent(context, OverlayService::class.java).setAction(ACTION_STOP))
        }
    }
}

/** Minimal Markdown for TextView: bullets, headings and **bold**. */
fun markdownToSpanned(md: String): CharSequence {
    val sb = SpannableStringBuilder()
    md.lines().forEachIndexed { i, raw ->
        var line = raw
        var boldLine = false
        Regex("^#{1,6}\\s+").find(line)?.let { line = line.substring(it.range.last + 1); boldLine = true }
        Regex("^\\s*[-*+]\\s+").find(line)?.let { line = "• " + line.substring(it.range.last + 1) }
        val lineStart = sb.length
        var last = 0
        Regex("\\*\\*(.+?)\\*\\*").findAll(line).forEach { m ->
            sb.append(line, last, m.range.first)
            val s = sb.length
            sb.append(m.groupValues[1])
            sb.setSpan(StyleSpan(Typeface.BOLD), s, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            last = m.range.last + 1
        }
        sb.append(line.substring(last))
        if (boldLine) sb.setSpan(StyleSpan(Typeface.BOLD), lineStart, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        if (i < md.lines().lastIndex) sb.append('\n')
    }
    return sb
}
