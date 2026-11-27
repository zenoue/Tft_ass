package com.tftass.app.ui

import android.app.Application
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.tftass.app.data.ChatTurn
import com.tftass.app.data.AiException
import com.tftass.app.data.GeminiService
import com.tftass.app.data.ModelInfo
import com.tftass.app.data.ImageUtil
import com.tftass.app.data.ReplyListener
import com.tftass.app.data.Settings
import com.tftass.app.data.SettingsStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class ChatViewModel(app: Application) : AndroidViewModel(app) {
    private val store = SettingsStore(app)

    var settings by mutableStateOf(store.load())
        private set

    val turns = mutableStateListOf<ChatTurn>()

    /** Text of the reply currently streaming, or null when idle. */
    var streaming by mutableStateOf<String?>(null)
        private set
    var status by mutableStateOf<String?>(null)
        private set
    var error by mutableStateOf<String?>(null)
        private set

    var pendingImage by mutableStateOf<String?>(null)
        private set

    private var job: Job? = null

    val isBusy get() = streaming != null

    fun saveSettings(s: Settings) {
        store.save(s)
        settings = store.load()
    }

    var models by mutableStateOf<List<ModelInfo>>(emptyList())
        private set
    var modelsMessage by mutableStateOf<String?>(null)
        private set

    /** Fetches available Gemini models using the key typed in Settings (not yet saved). */
    fun loadModels(apiKey: String) {
        modelsMessage = "Đang tải…"
        viewModelScope.launch {
            try {
                models = withContext(Dispatchers.IO) {
                    GeminiService(settings.copy(apiKey = apiKey.trim())).listModels()
                }
                modelsMessage = if (models.isEmpty()) "Không có model nào." else null
            } catch (e: AiException) {
                modelsMessage = e.message
            } catch (e: Exception) {
                modelsMessage = "Lỗi: ${e.message}"
            }
        }
    }

    fun attachImage(uri: Uri) {
        viewModelScope.launch {
            val b64 = withContext(Dispatchers.IO) {
                runCatching { ImageUtil.loadAsBase64Jpeg(getApplication(), uri) }.getOrNull()
            }
            if (b64 == null) error = "Không đọc được ảnh." else pendingImage = b64
        }
    }

    fun clearImage() { pendingImage = null }

    fun clearChat() {
        job?.cancel()
        turns.clear()
        streaming = null
        status = null
        error = null
    }

    fun dismissError() { error = null }

    fun send(text: String) {
        if (isBusy) return
        if (text.isBlank() && pendingImage == null) return
        if (settings.apiKey.isBlank()) {
            error = "Chưa có Gemini API key. Vào Cài đặt để nhập."
            return
        }
        turns.add(ChatTurn(fromUser = true, text = text.trim(), imageBase64 = pendingImage))
        pendingImage = null
        error = null
        streaming = ""
        status = "Đang gửi…"

        val history = turns.toList()
        val currentSettings = settings
        job = viewModelScope.launch {
            try {
                val reply = withContext(Dispatchers.IO) {
                    GeminiService(currentSettings).reply(history, overlay = false, object : ReplyListener {
                        override fun onText(delta: String) {
                            viewModelScope.launch(Dispatchers.Main) { streaming = (streaming ?: "") + delta }
                        }
                        override fun onStatus(status: String?) {
                            viewModelScope.launch(Dispatchers.Main) { this@ChatViewModel.status = status }
                        }
                    })
                }
                turns.add(ChatTurn(fromUser = false, text = reply.ifBlank { "(Không có nội dung trả lời)" }))
            } catch (e: AiException) {
                error = e.message
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                error = "Lỗi: ${e.message}"
            } finally {
                streaming = null
                status = null
            }
        }
    }
}
