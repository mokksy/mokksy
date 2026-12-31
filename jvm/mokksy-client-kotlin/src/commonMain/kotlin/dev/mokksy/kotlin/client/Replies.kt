@file:Suppress("TooManyFunctions")

package dev.mokksy.kotlin.client

import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlin.time.Duration

/** Options of every reply. */
@MokksyDsl
public open class ReplyOptions internal constructor() {
    /** Waits this long before replying. */
    public var delay: Duration = Duration.ZERO

    /** Response headers of the reply. */
    internal val headers = linkedMapOf<String, String>()

    /** Puts the members this type adds to the reply. */
    internal open fun writeTo(reply: JsonObjectBuilder) {
        // nothing but the delay and the headers
    }
}

/** A reply that can call tools. */
public open class ToolCallOptions internal constructor() : ReplyOptions() {
    internal val toolCalls = mutableListOf<JsonObject>()

    /** Adds a tool call without arguments. */
    public fun toolCall(name: String): Unit = toolCall(name, emptyMap(), null)

    /** Adds a tool call with a JSON object of arguments. */
    public fun toolCall(
        name: String,
        arguments: Map<String, Any?>,
    ): Unit = toolCall(name, arguments, null)

    /** Adds a tool call; a `null` [id] leaves it to the server. */
    public fun toolCall(
        name: String,
        arguments: Map<String, Any?>,
        id: String?,
    ) {
        toolCalls +=
            buildJsonObject {
                put("name", name)
                put("arguments", jsonOf(arguments))
                id?.let { put("id", it) }
            }
    }

    override fun writeTo(reply: JsonObjectBuilder) {
        if (toolCalls.isNotEmpty()) reply.put("toolCalls", JsonArray(toolCalls))
    }
}

/** A reply sent whole. */
public sealed interface TextContent {
    public var text: String?
}

/** A reply sent as a stream; give [chunks] or [responseFlow]. */
public sealed interface StreamContent {
    public var chunks: List<String>?

    /** Collected in full when the stub is registered, so it must be finite; use [chunkDelay] for timing. */
    public var responseFlow: Flow<String>?

    /** Waits this long between chunks. */
    public var chunkDelay: Duration
}

/** A whole reply of text, tool calls or both. */
public open class TextReply internal constructor() :
    ToolCallOptions(),
    TextContent {
    override var text: String? = null
}

/** A streamed reply, with tool calls if any. */
public open class StreamReply internal constructor() :
    ToolCallOptions(),
    StreamContent {
    override var chunks: List<String>? = null
    override var responseFlow: Flow<String>? = null
    override var chunkDelay: Duration = Duration.ZERO
}

/** Fields of OpenAI chat and Anthropic replies. */
public sealed interface ChatFields {
    public var finishReason: String?

    /** The id of the reply: the Anthropic message id, the OpenAI completion id or the Gemini response id. */
    public var messageId: String?
}

private fun JsonObjectBuilder.putChatFields(fields: ChatFields) {
    fields.finishReason?.let { put("finishReason", it) }
    fields.messageId?.let { put("messageId", it) }
}

public class ChatReply internal constructor() :
    TextReply(),
    ChatFields {
    override var finishReason: String? = null
    override var messageId: String? = null

    override fun writeTo(reply: JsonObjectBuilder) {
        super.writeTo(reply)
        reply.putChatFields(this)
    }
}

public class ChatStreamReply internal constructor() :
    StreamReply(),
    ChatFields {
    override var finishReason: String? = null
    override var messageId: String? = null

    override fun writeTo(reply: JsonObjectBuilder) {
        super.writeTo(reply)
        reply.putChatFields(this)
    }
}

/** What a Gemini reply adds. */
public sealed interface GeminiFields : ChatFields {
    /** `usageMetadata` fields that replace the computed counts, e.g. `thoughtsTokenCount`. */
    public var usage: Map<String, Long>?

    /** Blocks the prompt: no candidates; `promptFeedback.blockReason` is set, e.g. `SAFETY`. */
    public var blockReason: String?

    /** Adds a `SafetyRating` to the candidate, or to `promptFeedback` of a blocked prompt. */
    public fun safetyRating(
        category: String,
        probability: String,
    )

    /** Adds a raw `Part`, sent before the text, e.g. `inlineData` or a `thoughtSignature`. */
    public fun part(part: Map<String, Any?>)
}

internal class GeminiValues : GeminiFields {
    override var finishReason: String? = null
    override var messageId: String? = null
    override var usage: Map<String, Long>? = null
    override var blockReason: String? = null
    private val safetyRatings = mutableListOf<JsonElement>()
    val parts = mutableListOf<JsonElement>()

    override fun safetyRating(
        category: String,
        probability: String,
    ) {
        safetyRatings += jsonOf(mapOf("category" to category, "probability" to probability))
    }

    override fun part(part: Map<String, Any?>) {
        parts += jsonOf(part)
    }

    fun writeTo(reply: JsonObjectBuilder) {
        reply.putChatFields(this)
        usage?.let { counts ->
            require(counts.values.all { it >= 0 }) { "Token counts must not be negative: $counts" }
            reply.put("usage", jsonOf(counts))
        }
        blockReason?.let { reply.put("blockReason", it) }
        if (parts.isNotEmpty()) reply.put("parts", JsonArray(parts))
        if (safetyRatings.isNotEmpty()) reply.put("safetyRatings", JsonArray(safetyRatings))
    }
}

public class GeminiReply private constructor(
    internal val gemini: GeminiValues,
) : TextReply(),
    GeminiFields by gemini {
    internal constructor() : this(GeminiValues())

    override fun writeTo(reply: JsonObjectBuilder) {
        super.writeTo(reply)
        gemini.writeTo(reply)
    }
}

public class GeminiStreamReply private constructor(
    internal val gemini: GeminiValues,
) : StreamReply(),
    GeminiFields by gemini {
    internal constructor() : this(GeminiValues())

    override fun writeTo(reply: JsonObjectBuilder) {
        super.writeTo(reply)
        gemini.writeTo(reply)
    }
}

public class OllamaChatReply internal constructor() : TextReply() {
    public var finishReason: String? = null

    override fun writeTo(reply: JsonObjectBuilder) {
        super.writeTo(reply)
        finishReason?.let { reply.put("finishReason", it) }
    }
}

public class OllamaChatStreamReply internal constructor() : StreamReply() {
    public var finishReason: String? = null

    override fun writeTo(reply: JsonObjectBuilder) {
        super.writeTo(reply)
        finishReason?.let { reply.put("finishReason", it) }
    }
}

/** An Ollama `/api/generate` reply, which calls no tools. */
public class OllamaGenerateReply internal constructor() :
    ReplyOptions(),
    TextContent {
    override var text: String? = null
    public var finishReason: String? = null

    override fun writeTo(reply: JsonObjectBuilder) {
        finishReason?.let { reply.put("finishReason", it) }
    }
}

public class OllamaGenerateStreamReply internal constructor() :
    ReplyOptions(),
    StreamContent {
    override var chunks: List<String>? = null
    override var responseFlow: Flow<String>? = null
    override var chunkDelay: Duration = Duration.ZERO
    public var finishReason: String? = null

    override fun writeTo(reply: JsonObjectBuilder) {
        finishReason?.let { reply.put("finishReason", it) }
    }
}

/** An error reply of a provider: the server builds the provider's error body. */
public open class ErrorReply internal constructor() : ReplyOptions() {
    /** Required. */
    public var message: String? = null

    /** Sent as a `retry-after` header, in whole seconds rounded up. */
    public var retryAfter: Duration? = null
        set(value) {
            field = value
            putRetryAfter(value)
        }
}

/** An error reply of a provider whose error body has a `type`. */
public class TypedErrorReply internal constructor() : ErrorReply() {
    public var type: String? = null

    override fun writeTo(reply: JsonObjectBuilder) {
        type?.let { reply.put("type", it) }
    }
}

private const val MILLIS_PER_SECOND = 1000L

private fun ReplyOptions.putRetryAfter(value: Duration?) {
    if (value == null) {
        headers.remove("retry-after")
    } else {
        val millis = value.toWireMillis("retryAfter")
        val seconds = millis / MILLIS_PER_SECOND + if (millis % MILLIS_PER_SECOND == 0L) 0 else 1
        headers["retry-after"] = seconds.toString()
    }
}

/** An error reply of a plain HTTP stub: give [message], sent as text, or [json], sent as the body. */
public class HttpErrorReply internal constructor() : ReplyOptions() {
    public var message: String? = null

    /** A native value, as for `replyJson`. */
    public var json: Any? = null

    /** Sent as a `retry-after` header, in whole seconds rounded up. */
    public var retryAfter: Duration? = null
        set(value) {
            field = value
            putRetryAfter(value)
        }
}

/** Response headers and delay of an HTTP reply. */
public open class HeaderOptions internal constructor() : ReplyOptions() {
    /** Adds a response header. */
    public fun header(
        name: String,
        value: String,
    ) {
        headers[name] = value
    }
}

/** Options of `replyText` and `replyJson`. */
public open class HttpOptions internal constructor() : HeaderOptions() {
    /** 200 unless set. */
    public var status: Int? = null
}

/** An HTTP reply field by field; a body is sent as `application/json` unless a header says otherwise. */
public class HttpReply internal constructor() : HttpOptions() {
    public var body: String? = null
}

/** An OpenAI moderation result: the categories given are reported, the rest are not. */
public class ModerationReply internal constructor() : ReplyOptions() {
    public var flagged: Boolean? = null
    internal val categories = mutableListOf<JsonObject>()

    /** Adds a category with its score and the input types it applies to, such as `text` or `image`. */
    public fun category(
        name: String,
        score: Double,
        vararg inputTypes: String,
    ) {
        require(score.isFinite()) { "score must be finite" }
        categories +=
            buildJsonObject {
                put("name", name)
                put("score", score)
                if (inputTypes.isNotEmpty()) {
                    putJsonArray("inputTypes") { inputTypes.forEach { add(JsonPrimitive(it)) } }
                }
            }
    }
}

/** Options of an A2A reply in a JSON-RPC envelope. */
public open class A2aOptions internal constructor() : ReplyOptions() {
    /** Pins the response `id`, a string or a number; by default the request id is echoed. */
    public var responseId: Any? = null
        set(value) {
            require(value == null || value is String || value is Number) { "A JSON-RPC id is a string or a number" }
            field = value
        }

    override fun writeTo(reply: JsonObjectBuilder) {
        responseId?.let { reply.put("id", jsonOf(it)) }
    }
}

/** Options of a streamed A2A reply. */
public class A2aStreamOptions internal constructor() : A2aOptions() {
    /** Waits this long between events. */
    public var chunkDelay: Duration = Duration.ZERO
}

/** Options of an A2A stream without the JSON-RPC envelope. */
public class A2aBareOptions internal constructor() : ReplyOptions() {
    /** Waits this long between events. */
    public var chunkDelay: Duration = Duration.ZERO
}
