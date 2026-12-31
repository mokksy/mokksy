@file:Suppress("TooManyFunctions")

package dev.mokksy.kotlin.client

import kotlinx.coroutines.flow.toList
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Matches the request's `stream` flag; [whenMissing] is the API's default, which an absent flag also satisfies. */
internal fun streamIs(
    value: Boolean,
    whenMissing: Boolean,
) = buildJsonObject {
    put("path", "/stream")
    put(if (value == whenMissing) "equalsOrMissing" else "equals", JsonPrimitive(value))
}

/**
 * A text generation endpoint. [reply] and [replyText] answer a request that asks for no stream, [replyStream] one that
 * does, [replyError] both.
 */
public abstract class GenerationStub<S, M, W, T, E> internal constructor(
    client: MokksyClient,
    path: String,
    private val kind: String,
    private val streamsByDefault: Boolean,
) : ProviderStub<S, M, E>(client, path, kind.substringBefore('.'))
    where S : GenerationStub<S, M, W, T, E>,
          M : GenerationSpec,
          W : ReplyOptions,
          W : TextContent,
          T : ReplyOptions,
          T : StreamContent,
          E : ErrorReply {
    internal abstract fun wholeReply(): W

    internal abstract fun streamedReply(): T

    override val errorOffset: Boolean get() = true

    /** The route a whole or streamed reply answers. */
    internal open fun route(stream: Boolean): Route = Route(match = listOf(streamIs(stream, streamsByDefault)))

    /** Rejects a reply the provider cannot send. */
    internal open fun validate(reply: W) {
        require(reply.text != null || (reply as? ToolCallOptions)?.toolCalls?.isNotEmpty() == true) {
            if (reply is ToolCallOptions) "Reply needs text or a tool call" else "Reply needs text"
        }
    }

    internal open fun validateStream(
        reply: T,
        chunks: List<String>,
    ) {
        // an empty stream is valid
    }

    /** A reply field by field, e.g. `reply { toolCall("get_weather") }`. */
    public suspend infix fun reply(block: W.() -> Unit): RegisteredStub = whole(wholeReply().apply(block))

    /** Replies with text. */
    public suspend infix fun replyText(text: String): RegisteredStub = replyText(text) {}

    /** Replies with text and other reply fields. */
    public suspend fun replyText(
        text: String,
        block: W.() -> Unit,
    ): RegisteredStub {
        val reply = wholeReply().apply(block)
        require(reply.text == null) { "The text is already given" }
        reply.text = text
        return whole(reply)
    }

    /** A streamed reply, for example `replyStream { chunks = listOf("Hel", "lo") }`. */
    public suspend infix fun replyStream(block: T.() -> Unit): RegisteredStub =
        streamed(streamedReply().apply(block))

    /** A streamed reply, one event per chunk. */
    public suspend infix fun replyStream(chunks: List<String>): RegisteredStub = replyStream(chunks) {}

    /** Streams [chunks], with options. */
    public suspend fun replyStream(
        chunks: List<String>,
        block: T.() -> Unit,
    ): RegisteredStub {
        val reply = streamedReply().apply(block)
        require(reply.chunks == null && reply.responseFlow == null) { "The chunks are already given" }
        reply.chunks = chunks
        return streamed(reply)
    }

    private suspend fun whole(reply: W): RegisteredStub {
        validate(reply)
        return answer(kind, reply, route(stream = false)) {
            reply.text?.let { put("text", it) }
            putModel()
        }
    }

    private suspend fun streamed(reply: T): RegisteredStub {
        require(reply.chunks == null || reply.responseFlow == null) { "Give chunks or responseFlow, not both" }
        val chunks = reply.chunks ?: reply.responseFlow?.toList().orEmpty()
        validateStream(reply, chunks)
        return answer("$kind.stream", reply, route(stream = true)) {
            put("chunks", jsonOf(chunks))
            putMillis("chunkDelayMs", reply.chunkDelay)
            putModel()
        }
    }

    // a model that names the route is also the model version of the reply
    private fun kotlinx.serialization.json.JsonObjectBuilder.putModel() {
        definition.model?.let { put("model", it) }
    }
}

/**
 * What the chat builders of every provider offer, under the same names. Use it for provider-neutral test helpers:
 *
 * ```kotlin
 * suspend fun ChatApi<*, *, *, *>.askForWeather() =
 *     reply { toolCall("get_weather", mapOf("city" to "Tallinn")) }
 *
 * mokksy.openai.chat { model = "gpt-6-luna" }.askForWeather()
 * mokksy.gemini.generateContent().askForWeather()
 * ```
 */
public sealed interface ChatApi<out M : ChatMatchers, out W : TextReply, out T : StreamReply, out E : ErrorReply> {
    /** A copy that also matches what [block] sets. */
    public operator fun invoke(block: M.() -> Unit): ChatApi<M, W, T, E>

    public suspend infix fun reply(block: W.() -> Unit): RegisteredStub

    public suspend infix fun replyText(text: String): RegisteredStub

    public suspend fun replyText(
        text: String,
        block: W.() -> Unit,
    ): RegisteredStub

    public suspend infix fun replyStream(block: T.() -> Unit): RegisteredStub

    public suspend infix fun replyStream(chunks: List<String>): RegisteredStub

    public suspend fun replyStream(
        chunks: List<String>,
        block: T.() -> Unit,
    ): RegisteredStub

    public suspend fun replyError(
        status: Int,
        block: E.() -> Unit,
    ): RegisteredStub
}

/** A chat endpoint. */
@Suppress("AbstractClassCanBeConcreteClass") // one base per provider stub, not instantiable
public abstract class ChatStub<S, M, W, T, E> internal constructor(
    client: MokksyClient,
    path: String,
    kind: String,
    streamsByDefault: Boolean,
) : GenerationStub<S, M, W, T, E>(client, path, kind, streamsByDefault),
    ChatApi<M, W, T, E>
    where S : ChatStub<S, M, W, T, E>, M : ChatSpec, W : TextReply, T : StreamReply, E : ErrorReply
