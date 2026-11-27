package com.tftass.app.data

import com.anthropic.client.AnthropicClient
import com.anthropic.client.okhttp.AnthropicOkHttpClient
import com.anthropic.core.JsonValue
import com.anthropic.errors.AnthropicServiceException
import com.anthropic.errors.AnthropicIoException
import com.anthropic.errors.RateLimitException
import com.anthropic.errors.UnauthorizedException
import com.anthropic.helpers.MessageAccumulator
import com.anthropic.models.messages.Base64ImageSource
import com.anthropic.models.messages.ContentBlockParam
import com.anthropic.models.messages.MessageCreateParams
import com.anthropic.models.messages.MessageParam
import com.anthropic.models.messages.OutputConfig
import com.anthropic.models.messages.StopReason
import com.anthropic.models.messages.WebSearchTool20250305
import com.anthropic.models.messages.WebSearchTool20260209
import java.time.LocalDate

/** One chat turn as the UI keeps it. */
data class ChatTurn(
    val fromUser: Boolean,
    val text: String,
    /** Base64 JPEG of an attached screenshot (user turns only). */
    val imageBase64: String? = null,
)

/** Progress callbacks while a reply is streaming. */
interface ReplyListener {
    fun onText(delta: String)
    fun onStatus(status: String?)
}

class ClaudeException(message: String) : Exception(message)

/** Talks to the Claude API; all calls are blocking and must run off the main thread. */
class ClaudeService(private val settings: Settings) {

    private val client: AnthropicClient = AnthropicOkHttpClient.builder()
        .apiKey(settings.apiKey)
        .build()

    fun reply(history: List<ChatTurn>, listener: ReplyListener): String {
        val messages = history.map { it.toParam() }.toMutableList()
        val out = StringBuilder()

        // Web search can end a turn with pause_turn; resend to let Claude continue.
        repeat(MAX_CONTINUATIONS) {
            val params = buildParams(messages)
            val accumulator = MessageAccumulator.create()
            try {
                client.messages().createStreaming(params).use { stream ->
                    stream.stream().forEach { event ->
                        accumulator.accumulate(event)
                        event.contentBlockStart().ifPresent { start ->
                            val block = start.contentBlock()
                            when {
                                block.isServerToolUse() -> listener.onStatus("Đang tra cứu meta trên mạng…")
                                block.isText() -> listener.onStatus(null)
                                block.isThinking() -> listener.onStatus("Đang suy nghĩ…")
                            }
                        }
                        event.contentBlockDelta().ifPresent { d ->
                            d.delta().text().ifPresent { t ->
                                out.append(t.text())
                                listener.onText(t.text())
                            }
                        }
                    }
                }
            } catch (e: UnauthorizedException) {
                throw ClaudeException("API key không hợp lệ. Kiểm tra lại trong Cài đặt.")
            } catch (e: RateLimitException) {
                throw ClaudeException("Bị giới hạn tốc độ (429). Đợi một chút rồi thử lại.")
            } catch (e: AnthropicServiceException) {
                throw ClaudeException("Lỗi API (${e.statusCode()}): ${e.message}")
            } catch (e: AnthropicIoException) {
                throw ClaudeException("Lỗi mạng: ${e.message}")
            }

            val message = accumulator.message()
            when (message.stopReason().orElse(null)) {
                StopReason.PAUSE_TURN -> {
                    messages.add(message.toParam())
                    listener.onStatus("Đang tra cứu tiếp…")
                }
                StopReason.REFUSAL -> {
                    if (out.isEmpty()) throw ClaudeException("AI từ chối trả lời yêu cầu này.")
                    return out.toString()
                }
                StopReason.MAX_TOKENS -> {
                    out.append("\n\n_(Câu trả lời bị cắt do quá dài.)_")
                    return out.toString()
                }
                else -> return out.toString()
            }
        }
        return out.toString()
    }

    private fun buildParams(messages: List<MessageParam>): MessageCreateParams {
        val b = MessageCreateParams.builder()
            .model(settings.model.id)
            .maxTokens(32000L)
            .system(systemPrompt())
            .messages(messages)
            .outputConfig(OutputConfig.builder().effort(OutputConfig.Effort.MEDIUM).build())

        if (settings.webSearch) {
            if (settings.model == AiModel.HAIKU) {
                b.addTool(WebSearchTool20250305.builder().maxUses(5L).build())
            } else {
                b.addTool(WebSearchTool20260209.builder().maxUses(5L).build())
            }
        }
        if (settings.model != AiModel.HAIKU) {
            // Server-side refusal fallback: reroute a declined request instead of stopping.
            b.putAdditionalHeader("anthropic-beta", "server-side-fallback-2026-07-01")
            b.putAdditionalBodyProperty("fallbacks", JsonValue.from("default"))
        }
        return b.build()
    }

    private fun systemPrompt(): String = buildString {
        append(
            """
            You are an expert Teamfight Tactics (TFT) coach inside a mobile assistant app.
            Always answer in Vietnamese, concise and actionable, using short bullet points and **bold** for key decisions.
            Today's date is ${LocalDate.now()}.

            TFT changes every set and patch. Your memory of the current set, units, traits,
            augments and meta may be outdated, so when the question depends on the current
            set/patch (meta comps, tier lists, augment or item values), use web search to
            check the latest patch first (e.g. tactics.tools, metatft, mobalytics, official patch notes)
            and mention the patch you are relying on. Do not invent units, traits or augments.

            When the user sends a screenshot of their game, first read the state: stage/round,
            level and XP, gold, HP, board and bench units with star levels, items and components,
            shop, active traits and augments. Then advise in this order:
              1. Tình hình hiện tại (1-2 lines).
              2. Việc cần làm ngay: buy/sell, level or roll, which items to slam, positioning.
              3. Hướng đội hình nên đi tiếp và lý do.
            If something in the screenshot is unreadable, say so instead of guessing.
            For economy questions apply standard principles (interest thresholds at 10/20/30/40/50 gold,
            streaks, standard level timings) and adapt them to HP and lobby strength.
            """.trimIndent()
        )
        if (settings.rank.isNotBlank()) {
            append("\n\nThe player's rank is: ${settings.rank}. Tailor the difficulty of advice to it.")
        }
    }

    private fun ChatTurn.toParam(): MessageParam {
        return if (fromUser) {
            val blocks = buildList {
                imageBase64?.let {
                    add(
                        ContentBlockParam.ofImage(
                            Base64ImageSource.builder()
                                .mediaType(Base64ImageSource.MediaType.IMAGE_JPEG)
                                .data(it)
                                .build()
                        )
                    )
                }
                add(ContentBlockParam.ofText(text.ifBlank { "Phân tích ảnh chụp màn hình này giúp tôi." }))
            }
            MessageParam.ofUserOfContentBlockParams(blocks)
        } else {
            MessageParam.ofAssistant(text)
        }
    }

    private companion object {
        const val MAX_CONTINUATIONS = 4
    }
}
