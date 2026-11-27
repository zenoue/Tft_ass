package com.tftass.app.data

import android.content.Context

const val DEFAULT_MODEL = "gemini-3.8-flash"

data class Settings(
    val apiKey: String = "",
    /** Gemini model code, e.g. "gemini-3.8-flash". Can be refreshed from the models list API. */
    val model: String = DEFAULT_MODEL,
    val webSearch: Boolean = true,
    val rank: String = "",
)

/**
 * SharedPreferences-backed settings. The API key stays on the device
 * (app-private storage, backups disabled in the manifest).
 */
class SettingsStore(context: Context) {
    private val prefs = context.getSharedPreferences("tft_settings", Context.MODE_PRIVATE)

    fun load(): Settings = Settings(
        apiKey = prefs.getString(KEY_API, "") ?: "",
        model = prefs.getString(KEY_MODEL, null)?.takeIf { it.startsWith("gemini") || it.startsWith("gemma") }
            ?: DEFAULT_MODEL,
        webSearch = prefs.getBoolean(KEY_WEB, true),
        rank = prefs.getString(KEY_RANK, "") ?: "",
    )

    fun save(s: Settings) {
        prefs.edit()
            .putString(KEY_API, s.apiKey.trim())
            .putString(KEY_MODEL, s.model.trim().removePrefix("models/").ifBlank { DEFAULT_MODEL })
            .putBoolean(KEY_WEB, s.webSearch)
            .putString(KEY_RANK, s.rank.trim())
            .apply()
    }

    private companion object {
        // Key names differ from the first (Claude-based) build so stale values are not reused.
        const val KEY_API = "gemini_api_key"
        const val KEY_MODEL = "gemini_model"
        const val KEY_WEB = "web_search"
        const val KEY_RANK = "rank"
    }
}
