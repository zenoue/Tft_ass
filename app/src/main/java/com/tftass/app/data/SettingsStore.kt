package com.tftass.app.data

import android.content.Context

/** AI model choices shown in Settings. Opus is the default (most capable). */
enum class AiModel(val id: String, val label: String) {
    OPUS("claude-opus-5-5", "Claude Opus 5.5 (mạnh nhất)"),
    SONNET("claude-sonnet-5-5", "Claude Sonnet 5.5 (nhanh, rẻ hơn)"),
    HAIKU("claude-haiku-5-5", "Claude Haiku 5.5 (rất nhanh, rẻ nhất)");

    companion object {
        fun fromId(id: String?): AiModel = entries.firstOrNull { it.id == id } ?: OPUS
    }
}

data class Settings(
    val apiKey: String = "",
    val model: AiModel = AiModel.OPUS,
    val webSearch: Boolean = true,
    val rank: String = "",
)

/**
 * Simple SharedPreferences-backed settings. The API key stays on the device
 * (app-private storage, backups disabled in the manifest).
 */
class SettingsStore(context: Context) {
    private val prefs = context.getSharedPreferences("tft_settings", Context.MODE_PRIVATE)

    fun load(): Settings = Settings(
        apiKey = prefs.getString(KEY_API, "") ?: "",
        model = AiModel.fromId(prefs.getString(KEY_MODEL, null)),
        webSearch = prefs.getBoolean(KEY_WEB, true),
        rank = prefs.getString(KEY_RANK, "") ?: "",
    )

    fun save(s: Settings) {
        prefs.edit()
            .putString(KEY_API, s.apiKey.trim())
            .putString(KEY_MODEL, s.model.id)
            .putBoolean(KEY_WEB, s.webSearch)
            .putString(KEY_RANK, s.rank.trim())
            .apply()
    }

    private companion object {
        const val KEY_API = "api_key"
        const val KEY_MODEL = "model"
        const val KEY_WEB = "web_search"
        const val KEY_RANK = "rank"
    }
}
