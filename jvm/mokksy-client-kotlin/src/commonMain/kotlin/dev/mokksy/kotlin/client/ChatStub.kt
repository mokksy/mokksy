@file:Suppress("TooManyFunctions")

package dev.mokksy.kotlin.client

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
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
 *     .matchContains("/messages/[role=tool]/content", "sunny")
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
) : Stub<S>(server, path) {
    private var finishReason: String? = null
    private var messageId: String? = null
    private val toolCalls = mutableListOf<JsonObject>()
    internal var chunkDelay = Duration.ZERO
        private set

    public fun model(value: String): S = matchValue("/model", value)

    public fun temperature(value: Double): S = matchValue("/temperature", value)

    public fun topP(value: Double): S = matchValue("/top_p", value)

    public fun maxTokens(value: Long): S = matchValue(maxTokensPath, value)

    public fun userMessageContains(text: String): S = matchContains("/messages/[role=user]/content", text)

    public fun systemMessageContains(text: String): S = matchContains(systemPath, text)

    /** Pins the id of the reply (Anthropic message id, OpenAI completion id). */
    public fun messageId(value: String): S {
        messageId = value
        return self()
    }

    public fun finishReason(value: String): S {
        finishReason = value
        return self()
    }

    public fun delayBetweenChunks(value: Duration): S {
        chunkDelay = value
        return self()
    }

    /**
     * Adds a tool call to the reply; [arguments] is a JSON object. The finish reason becomes
     * `tool_calls` (OpenAI) or `tool_use` (Anthropic) unless [finishReason] is set.
     */
    public fun toolCall(
        name: String,
        arguments: String,
    ): S {
        toolCalls +=
            buildJsonObject {
                put("name", name)
                put("arguments", Json.parseToJsonElement(arguments))
            }
        return self()
    }

    init {
        errorPriority = 1
        errorMatch = listOf(matcher("method", "equals", JsonPrimitive("POST")))
    }

    public suspend fun replyText(text: String): RegisteredStub {
        return send(kind, extraMatch = listOf(streamMatch("equalsOrMissing", false))) {
            put("text", text)
            putOptions()
        }
    }

    /** Replies with the tool calls added by [toolCall] and no text. For a stream, use `replyStream(emptyList())`. */
    public suspend fun replyToolCalls(): RegisteredStub {
        check(toolCalls.isNotEmpty()) { "call toolCall(...) before replyToolCalls()" }
        return send(kind, extraMatch = listOf(streamMatch("equalsOrMissing", false))) { putOptions() }
    }

    public suspend fun replyStream(chunks: List<String>): RegisteredStub {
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
        if (toolCalls.isNotEmpty()) put("toolCalls", JsonArray(toolCalls.toList()))
        finishReason?.let { put(finishKey, it) }
        messageId?.let { put("messageId", it) }
    }
}
