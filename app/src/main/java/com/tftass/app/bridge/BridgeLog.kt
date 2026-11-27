package com.tftass.app.bridge

import androidx.compose.runtime.mutableStateListOf
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Bridge event log shown in the app (every remote command appears here, prefixed with "claude$"). */
object BridgeLog {
    private const val MAX = 200
    private val fmt = SimpleDateFormat("HH:mm:ss", Locale.US)
    val lines = mutableStateListOf<String>()
    private val plain = ArrayDeque<String>()

    fun info(msg: String) = add(msg)
    fun err(msg: String) = add("! $msg")
    fun remote(cmd: String) = add("claude$ $cmd")

    private fun add(msg: String) {
        val line = "${fmt.format(Date())}  $msg"
        synchronized(plain) {
            plain.addLast(line)
            while (plain.size > MAX) plain.removeFirst()
        }
        android.os.Handler(android.os.Looper.getMainLooper()).post {
            lines.add(line)
            while (lines.size > MAX) lines.removeAt(0)
        }
    }

    fun dump(): String = synchronized(plain) { plain.joinToString("\n") }
}
