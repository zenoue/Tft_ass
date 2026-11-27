package com.tftass.app.data

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

/** One chat turn as the app keeps it. */
data class ChatTurn(
    val fromUser: Boolean,
    val text: String,
    /** Base64 JPEG of an attached screenshot (user turns only). */
    val imageBase64: String? = null,
)

/** Progress callbacks while a reply is streaming (called on a background thread). */
interface ReplyListener {
    fun onText(delta: String)
    fun onStatus(status: String?)
}

class AiException(message: String) : Exception(message)

data class ModelInfo(val id: String, val displayName: String)

/**
 * Minimal Gemini API client over REST (generateContent / streamGenerateContent with SSE).
 * All calls are blocking and must run off the main thread.
 */
class GeminiService(private val settings: Settings) {

    fun reply(history: List<ChatTurn>, overlay: Boolean, listener: ReplyListener): String {
        if (settings.apiKey.isBlank()) throw AiException("Chưa có Gemini API key. Vào Cài đặt để nhập.")
        val body = buildBody(history, overlay).toString()
        val request = Request.Builder()
            .url("$BASE/models/${settings.model}:streamGenerateContent?alt=sse")
            .header("x-goog-api-key", settings.apiKey)
            .post(body.toRequestBody(JSON))
            .build()

        listener.onStatus(if (settings.webSearch) "Đang phân tích & tra cứu…" else "Đang phân tích…")
        val out = StringBuilder()
        var finishReason: String? = null
        var blockReason: String? = null
        try {
            client.newCall(request).execute().use { resp ->
                if (!resp.isSuccessful) throw AiException(errorMessage(resp.code, resp.body?.string()))
                val source = resp.body?.source() ?: throw AiException("Phản hồi rỗng từ Gemini.")
                while (true) {
                    val line = source.readUtf8Line() ?: break
                    if (!line.startsWith("data:")) continue
                    val chunk = runCatching { JSONObject(line.removePrefix("data:").trim()) }.getOrNull() ?: continue
                    chunk.optJSONObject("promptFeedback")?.optString("blockReason")?.takeIf { it.isNotEmpty() }
                        ?.let { blockReason = it }
                    val cand = chunk.optJSONArray("candidates")?.optJSONObject(0) ?: continue
                    cand.optString("finishReason").takeIf { it.isNotEmpty() }?.let { finishReason = it }
                    val parts = cand.optJSONObject("content")?.optJSONArray("parts") ?: continue
                    for (i in 0 until parts.length()) {
                        val p = parts.getJSONObject(i)
                        if (p.optBoolean("thought")) continue
                        val t = p.optString("text")
                        if (t.isNotEmpty()) {
                            if (out.isEmpty()) listener.onStatus(null)
                            out.append(t)
                            listener.onText(t)
                        }
                    }
                }
            }
        } catch (e: IOException) {
            throw AiException("Lỗi mạng: ${e.message}")
        }

        blockReason?.let { throw AiException("Gemini chặn yêu cầu này ($it).") }
        if (out.isEmpty() && finishReason != null && finishReason != "STOP") {
            throw AiException("Gemini không trả lời (lý do: $finishReason).")
        }
        if (finishReason == "MAX_TOKENS") out.append("\n\n_(Câu trả lời bị cắt do quá dài.)_")
        return out.toString()
    }

    /** Lists models that support generateContent, for the Settings picker. */
    fun listModels(): List<ModelInfo> {
        if (settings.apiKey.isBlank()) throw AiException("Nhập API key trước.")
        val request = Request.Builder()
            .url("$BASE/models?pageSize=1000")
            .header("x-goog-api-key", settings.apiKey)
            .build()
        try {
            client.newCall(request).execute().use { resp ->
                val text = resp.body?.string()
                if (!resp.isSuccessful) throw AiException(errorMessage(resp.code, text))
                val arr = JSONObject(text ?: "{}").optJSONArray("models") ?: JSONArray()
                return (0 until arr.length()).map { arr.getJSONObject(it) }
                    .filter { m ->
                        val methods = m.optJSONArray("supportedGenerationMethods") ?: JSONArray()
                        (0 until methods.length()).any { methods.getString(it) == "generateContent" }
                    }
                    .map { ModelInfo(it.getString("name").removePrefix("models/"), it.optString("displayName")) }
                    .filter { it.id.startsWith("gemini") }
                    .sortedByDescending { it.id }
            }
        } catch (e: IOException) {
            throw AiException("Lỗi mạng: ${e.message}")
        }
    }

    private fun buildBody(history: List<ChatTurn>, overlay: Boolean): JSONObject {
        val contents = JSONArray()
        history.forEach { turn ->
            val parts = JSONArray()
            turn.imageBase64?.let {
                parts.put(JSONObject().put("inlineData", JSONObject().put("mimeType", "image/jpeg").put("data", it)))
            }
            val text = turn.text.ifBlank { if (turn.fromUser) "Phân tích ảnh chụp màn hình này giúp tôi." else "…" }
            parts.put(JSONObject().put("text", text))
            contents.put(JSONObject().put("role", if (turn.fromUser) "user" else "model").put("parts", parts))
        }
        return JSONObject()
            .put("systemInstruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", Prompts.system(settings, overlay)))))
            .put("contents", contents)
            .apply {
                if (settings.webSearch) put("tools", JSONArray().put(JSONObject().put("googleSearch", JSONObject())))
            }
            .put("generationConfig", JSONObject().put("maxOutputTokens", if (overlay) 4096 else 16384))
    }

    private fun errorMessage(code: Int, body: String?): String {
        val msg = runCatching { JSONObject(body ?: "").getJSONObject("error").getString("message") }.getOrNull()
        return when (code) {
            400 -> "Yêu cầu không hợp lệ: ${msg ?: code}"
            401, 403 -> "API key không hợp lệ hoặc không có quyền. Kiểm tra lại trong Cài đặt."
            404 -> "Không tìm thấy model \"${settings.model}\". Vào Cài đặt → Tải danh sách model."
            429 -> "Hết hạn mức (429). Đợi một chút rồi thử lại."
            else -> "Lỗi Gemini ($code): ${msg ?: "không rõ"}"
        }
    }

    companion object {
        private const val BASE = "https://generativelanguage.googleapis.com/v1beta"
        private val JSON = "application/json; charset=utf-8".toMediaType()
        private val client = OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(120, TimeUnit.SECONDS)
            .build()
    }
}
