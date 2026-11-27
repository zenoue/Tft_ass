package com.tftass.app.bridge

import android.content.Context
import java.io.File
import java.security.SecureRandom

/** Bridge settings, stored privately inside the app (same scheme as Claude-Code-Bridge-ADB). */
class BridgeConfig(private val ctx: Context) {
    private val sp = ctx.getSharedPreferences("tft_bridge", Context.MODE_PRIVATE)

    /** Shared secret used to sign commands. Generated on first use. */
    var password: String
        get() = synchronized(LOCK) {
            sp.getString("password", null)?.takeIf { it.length >= MIN_PASSWORD }
                ?: random(24).also { sp.edit().putString("password", it).commit() }
        }
        set(v) { synchronized(LOCK) { sp.edit().putString("password", v).commit() } }

    /** Fixed address: secret ntfy.sh topic where the current tunnel URL is published (signed). */
    val bridgeId: String
        get() = synchronized(LOCK) { sp.getString("bridgeId", null)?.takeIf { it.length >= 20 } ?: newBridgeId() }

    fun newBridgeId(): String = synchronized(LOCK) {
        ("tft-" + random(24)).also { sp.edit().putString("bridgeId", it).commit() }
    }

    fun newPassword(): String = random(24).also { password = it }

    var enabled: Boolean get() = sp.getBoolean("enabled", false); set(v) = sp.edit().putBoolean("enabled", v).apply()
    /** Recognise the board every few seconds while the overlay is on. */
    var autoScan: Boolean get() = sp.getBoolean("autoScan", true); set(v) = sp.edit().putBoolean("autoScan", v).apply()
    val httpPort: Int get() = sp.getInt("httpPort", 8766)
    val sshKey: File get() = File(ctx.filesDir, "tunnel_key")

    companion object {
        const val MIN_PASSWORD = 12
        private val LOCK = Any()
        private const val CHARS = "ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnpqrstuvwxyz23456789"

        fun random(len: Int): String {
            val r = SecureRandom()
            return (1..len).map { CHARS[r.nextInt(CHARS.length)] }.joinToString("")
        }
    }
}
