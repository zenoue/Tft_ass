package com.tftass.app.bridge

import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.net.ServerSocket
import java.util.concurrent.TimeUnit

/**
 * Runs the real tools/tft_bridge.py against the real LocalServer + BridgeApi (no tunnel):
 * signing, replay protection and error codes must agree on both sides.
 */
class BridgeEndToEndTest {
    private val password = "test-password-123456"
    private lateinit var server: LocalServer
    private var port = 0
    private val received = mutableListOf<Pair<String, String>>()

    @Before
    fun setUp() {
        port = ServerSocket(0).use { it.localPort }
        val api = BridgeApi({ password }, { type, cmd, _ ->
            synchronized(received) { received.add(type to cmd) }
            when (type) {
                "ping" -> BridgeApi.Reply(0, JSONObject().put("app", "TFT Assistant").toString())
                "state" -> BridgeApi.Reply(0, BOARD)
                "scan" -> BridgeApi.Reply(BridgeApi.EXIT_NO_CAPTURE, "No screen capture")
                "calibrate" -> BridgeApi.Reply(0, JSONObject().put("saved", true).toString())
                else -> BridgeApi.Reply(BridgeApi.EXIT_BAD_REQUEST, "Unknown type")
            }
        })
        server = LocalServer(port, api::handle).also { it.start() }
    }

    @After
    fun tearDown() = server.stop()

    private fun run(pw: String, vararg args: String): Pair<Int, String> {
        val script = File("../tools/tft_bridge.py").canonicalFile
        val pb = ProcessBuilder(listOf("python3", script.path) + args).redirectErrorStream(true)
        pb.environment().apply {
            put("TFT_BRIDGE_URL", "http://127.0.0.1:$port")
            put("TFT_BRIDGE_PASSWORD", pw)
            remove("TFT_BRIDGE_ID")
            put("XDG_CACHE_HOME", File(System.getProperty("java.io.tmpdir"), "tftb-cache").path)
        }
        val p = pb.start()
        val out = p.inputStream.bufferedReader().readText()
        assertTrue(p.waitFor(60, TimeUnit.SECONDS))
        return p.exitValue() to out
    }

    @Test
    fun pingAndState() {
        val (c1, o1) = run(password, "ping")
        assertEquals(o1, 0, c1)
        assertTrue(o1.contains("TFT Assistant"))
        val (c2, o2) = run(password, "state")
        assertEquals(o2, 0, c2)
        assertTrue(o2.contains("\"Ahri\""))
    }

    @Test
    fun wrongPasswordIsRejected() {
        val (c, o) = run("wrong-password-xxxxx", "ping")
        assertEquals(1, c)
        assertTrue(o, o.contains("wrong password"))
        assertTrue(synchronized(received) { received.isEmpty() })
    }

    @Test
    fun appErrorIsReported() {
        val (c, o) = run(password, "scan")
        assertEquals(1, c)
        assertTrue(o, o.contains("-7"))
    }

    @Test
    fun calibrateSendsLayoutJson() {
        val f = File.createTempFile("layout", ".json").apply {
            writeText("""{"rows":[[[0.3,0.4],[0.7,0.4]],[[0.3,0.5],[0.7,0.5]],[[0.3,0.6],[0.7,0.6]],[[0.3,0.7],[0.7,0.7]]],"bench":[[0.2,0.85],[0.8,0.85]]}""")
        }
        val (c, o) = run(password, "calibrate", f.path)
        assertEquals(o, 0, c)
        val (type, cmd) = synchronized(received) { received.last() }
        assertEquals("calibrate", type)
        assertEquals(4, JSONObject(cmd).getJSONArray("rows").length())
    }

    @Test
    fun replayedRequestIsRefused() {
        val ts = System.currentTimeMillis()
        val nonce = "abcdef0123456789"
        val sig = Crypto.sign(password, ts, ts, "ping", "", nonce)
        val body = JSONObject().put("seq", ts).put("ts", ts).put("type", "ping").put("cmd", "")
            .put("nonce", nonce).put("sig", sig).toString()
        val api = BridgeApi({ password }, { _, _, _ -> BridgeApi.Reply(0, "ok") })
        val req = LocalServer.Request("POST", "/cmd", emptyMap(), body)
        assertEquals(200, api.handle(req).code)
        assertEquals(409, api.handle(req).code)
    }

    private companion object {
        const val BOARD = """{"ts":1,"board":[{"slot":"b14","row":1,"col":4,"unit":"Ahri","stars":2,"conf":0.97}],"bench":[]}"""
    }
}
