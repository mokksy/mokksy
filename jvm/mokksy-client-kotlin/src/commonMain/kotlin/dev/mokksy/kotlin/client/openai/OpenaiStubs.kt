package dev.mokksy.kotlin.client.openai

import dev.mokksy.kotlin.client.ChatStub
import dev.mokksy.kotlin.client.MokksyServer
import dev.mokksy.kotlin.client.RegisteredStub
import dev.mokksy.kotlin.client.Stub
import dev.mokksy.kotlin.client.matcher
import dev.mokksy.kotlin.client.rows
import dev.mokksy.kotlin.client.strings
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlin.time.Duration

/** OpenAI endpoints; obtain with [MokksyServer.openai]. */
public class OpenAi internal constructor(
    private val server: MokksyServer,
) {
    public fun chat(): OpenaiChatStub = OpenaiChatStub(server)

    public fun responses(): ResponsesStub = ResponsesStub(server)

    public fun embeddings(): EmbeddingsStub = EmbeddingsStub(server)

    public fun moderation(): ModerationStub = ModerationStub(server)
}

/** OpenAI `/v1/chat/completions` stub. */
public class OpenaiChatStub internal constructor(
    server: MokksyServer,
) : ChatStub<OpenaiChatStub>(
        server,
        "/v1/chat/completions",
        "openai.chat",
        "finishReason",
        "/messages/[role=system]/content",
        "/max_completion_tokens",
    ) {
    public fun seed(value: Int): OpenaiChatStub = matchValue("/seed", value)

    /** A tool result in the history contains `text`. */
    public fun toolResultContains(text: String): OpenaiChatStub =
        matchContains("/messages/[role=tool]/content", text)
}

/**
 * OpenAI Responses API stubs (`POST /v1/responses`); input items are matched by substring.
 *
 * ```kotlin
 * mokksy.openai().responses().userMessageContains("weather")
 *     .toolCall("get_weather", """{"city":"Tallinn"}""")
 *     .replyToolCalls()
 * ```
 */
@Suppress("TooManyFunctions")
public class ResponsesStub internal constructor(
    server: MokksyServer,
) : Stub<ResponsesStub>(server, "/v1/responses") {
    private val toolCalls = mutableListOf<JsonObject>()
    private var chunkDelay = Duration.ZERO

    init {
        // Specificity is compared before priority: an always-true condition offsets the `stream`
        // condition of replyText.
        errorPriority = 1
        errorMatch = listOf(matcher("method", "equals", JsonPrimitive("POST")))
    }

    public fun model(value: String): ResponsesStub = matchValue("/model", value)

    public fun temperature(value: Double): ResponsesStub = matchValue("/temperature", value)

    public fun maxOutputTokens(value: Long): ResponsesStub = matchValue("/max_output_tokens", value)

    public fun instructionsContains(text: String): ResponsesStub = matchContains("/instructions", text)

    public fun userMessageContains(text: String): ResponsesStub = inputContains(text)

    /** Any string inside `input` (text, image URL, file id or file name) must contain [text]. */
    public fun inputContains(text: String): ResponsesStub = matchContains("/input", text)

    /** A tool result in the history contains `text`. */
    public fun toolResultContains(text: String): ResponsesStub =
        matchContains("/input/[type=function_call_output]/output", text)

    public fun delayBetweenChunks(value: Duration): ResponsesStub {
        chunkDelay = value
        return this
    }

    /** Adds a `function_call` output item to the reply; [arguments] is a JSON object. */
    public fun toolCall(
        name: String,
        arguments: String,
    ): ResponsesStub {
        toolCalls +=
            buildJsonObject {
                put("name", name)
                put("arguments", Json.parseToJsonElement(arguments))
            }
        return this
    }

    /** Answers requests with `stream` false or omitted. */
    public suspend fun replyText(text: String): RegisteredStub {
        return send("openai.responses", extraMatch = listOf(notStreaming())) {
            put("text", text)
            putToolCalls()
        }
    }

    /** Replies with the tool calls added by [toolCall] and no text. For a stream, use `replyStream(emptyList())`. */
    public suspend fun replyToolCalls(): RegisteredStub {
        check(toolCalls.isNotEmpty()) { "call toolCall(...) before replyToolCalls()" }
        return send("openai.responses", extraMatch = listOf(notStreaming())) { putToolCalls() }
    }

    /** Server-sent events, one `response.output_text.delta` per chunk; answers only `stream: true`. */
    public suspend fun replyStream(chunks: List<String>): RegisteredStub {
        val streaming = matcher("/stream", "equals", JsonPrimitive(true))
        return send("openai.responses.stream", extraMatch = listOf(streaming)) {
            put("chunks", strings(chunks))
            putToolCalls()
            putChunkDelay(chunkDelay)
        }
    }

    private fun notStreaming() = matcher("/stream", "equalsOrMissing", JsonPrimitive(false))

    private fun JsonObjectBuilder.putToolCalls() {
        if (toolCalls.isNotEmpty()) put("toolCalls", JsonArray(toolCalls.toList()))
    }
}

/** OpenAI `/v1/embeddings` stubs. */
public class EmbeddingsStub internal constructor(
    server: MokksyServer,
) : Stub<EmbeddingsStub>(server, "/v1/embeddings") {
    public fun model(value: String): EmbeddingsStub = matchValue("/model", value)

    public fun inputContains(text: String): EmbeddingsStub = matchContains("/input", text)

    /** Replies with one embedding vector per row. */
    public suspend fun replyEmbeddings(vararg vectors: FloatArray): RegisteredStub {
        return send("openai.embeddings") { put("embeddings", rows(vectors)) }
    }
}

/** OpenAI `/v1/moderations` stubs. */
public class ModerationStub internal constructor(
    server: MokksyServer,
) : Stub<ModerationStub>(server, "/v1/moderations") {
    private val categories = mutableListOf<JsonObject>()

    public fun model(value: String): ModerationStub = matchValue("/model", value)

    public fun inputContains(text: String): ModerationStub = matchContains("/input", text)

    /** Marks a category as triggered with the given score and applied input types (e.g. "text", "image"). */
    public fun category(
        name: String,
        score: Double,
        vararg inputTypes: String,
    ): ModerationStub =
        apply {
            categories +=
                buildJsonObject {
                    put("name", name)
                    put("score", score)
                    putJsonArray("inputTypes") { inputTypes.forEach { add(it) } }
                }
        }

    public suspend fun replyFlagged(flagged: Boolean): RegisteredStub {
        return send("openai.moderation") {
            if (flagged) put("flagged", true)
            put("categories", JsonArray(categories))
        }
    }
}
