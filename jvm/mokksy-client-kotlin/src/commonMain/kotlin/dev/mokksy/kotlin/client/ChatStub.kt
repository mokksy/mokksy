@file:Suppress("TooManyFunctions")

package dev.mokksy.kotlin.client

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.put
import kotlin.time.Duration

internal fun strings(values: List<String>) = JsonArray(values.map(::JsonPrimitive))

internal fun rows(vectors: Array<out FloatArray>) =
    JsonArray(vectors.map { row -> JsonArray(row.map { JsonPrimitive(it) }) })

/**
 * Shared builder of the OpenAI chat-completions and Anthropic messages stubs, see
 * [dev.mokksy.kotlin.client.openai.OpenaiChatStub] and [dev.mokksy.kotlin.client.anthropic.AnthropicMessagesStub].
 *
 * ```kotlin
 * mokksy.openai().chat().userMessageContains("weather")
 *     .toolCall("get_weather", """{"city":"Tallinn"}""")
 *     .replyToolCalls()
 * // the next turn carries the tool result; this stub is more specific, so it wins
 * mokksy.openai().chat().userMessageContains("weather")
 *     .toolResultContains("sunny")
 *     .replyText("It is sunny")
 * ```
 */
@Suppress("AbstractClassCanBeConcreteClass", "LongParameterList")
public abstract class ChatStub<S : ChatStub<S>> internal constructor(
    server: MokksyServer,
    path: String,
    private val kind: String,
    private val finishKey: String,
    private val systemPath: String,
    private val maxTokensPath: String,
) : Stub<S>(server, path),
    ChatApi<S> {
    private var finishReason: String? = null
    private var messageId: String? = null
    internal var chunkDelay = Duration.ZERO
        private set

    public fun model(value: String): S = matchValue("/model", value)

    public fun temperature(value: Double): S = matchNear("/temperature", value)

    public fun topP(value: Double): S = matchNear("/top_p", value)

    override fun maxOutputTokens(value: Long): S = matchValue(maxTokensPath, value)

    override fun userMessageContains(text: String): S = matchContains("/messages/[role=user]/content", text)

    override fun systemMessageContains(text: String): S = matchContains(systemPath, text)

    /** Pins the id of the reply (Anthropic message id, OpenAI completion id). */
    public fun messageId(value: String): S {
        messageId = value
        return self()
    }

    public fun finishReason(value: String): S {
        finishReason = value
        return self()
    }

    override fun delayBetweenChunks(value: Duration): S {
        chunkDelay = value
        return self()
    }

    /**
     * Adds a tool call to the reply; [arguments] is a JSON object. The finish reason becomes
     * `tool_calls` (OpenAI) or `tool_use` (Anthropic) unless [finishReason] is set.
     */
    override fun toolCall(
        name: String,
        arguments: String,
        id: String?,
    ): S = addToolCall(name, arguments, id)

    init {
        errorPriority = 1
        errorMatch = listOf(matcher("method", "equals", JsonPrimitive("POST")))
    }

    override suspend fun replyText(text: String): RegisteredStub {
        return send(kind, extraMatch = listOf(streamMatch("equalsOrMissing", false))) {
            put("text", text)
            putOptions()
        }
    }

    override suspend fun replyToolCalls(): RegisteredStub {
        requireToolCalls()
        return send(kind, extraMatch = listOf(streamMatch("equalsOrMissing", false))) { putOptions() }
    }

    override suspend fun replyStream(chunks: List<String>): RegisteredStub {
        return send("$kind.stream", extraMatch = listOf(streamMatch("equals", true))) {
            put("chunks", strings(chunks))
            putOptions()
            putChunkDelay(chunkDelay)
        }
    }

    private fun streamMatch(
        condition: String,
        value: Boolean,
    ) = matcher("/stream", condition, JsonPrimitive(value))

    private fun JsonObjectBuilder.putOptions() {
        putToolCalls()
        finishReason?.let { put(finishKey, it) }
        messageId?.let { put("messageId", it) }
    }
}
