package dev.mokksy.kotlin.client

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long

/**
 * One entry of the server's journal, as returned by [MokksyServer.events]. A typed query, such as
 * [EventQuery.response], returns the matching subtype. A property that does not apply to an event is `null`;
 * a type this client does not know is a plain `Event`.
 *
 * ```kotlin
 * val response = mokksy.awaitEvent(EventQuery.response().path("/payments"))
 * response.status shouldBe 201
 * ```
 */
public open class Event internal constructor(
    private val wire: JsonObject,
) {
    internal val data: RecordedRequest = RecordedRequest(wire)

    /** Position in the journal; grows in the order events are recorded. */
    public val seq: Long = wire.getValue("seq").jsonPrimitive.long

    /** The [seq] of the `request` or `webhook` that began the exchange; WebSocket events carry that of the handshake. */
    public val exchange: Long = wire.getValue("exchange").jsonPrimitive.long

    /**
     * What happened: `request`, `response`, `chunk`, `open`, `received`, `sent`, `close`, `webhook` or
     * `webhookReply`.
     *
     * A WebSocket `sent` is recorded once the write succeeds, so a client may get the message just before the
     * event is visible, and the `received` event of its answer may come first: await `sent`, do not query once.
     */
    public val type: String = wire.getValue("type").jsonPrimitive.content

    /** The method of the request that the event belongs to. */
    public val method: String get() = data.method

    /** The path of the request that the event belongs to, without the scope prefix. */
    public val path: String get() = data.path

    /** As [RecordedRequest.scope]. */
    public val scope: String? get() = data.scope

    /** As [RecordedRequest.matchedStub]. */
    public val matchedStub: String? get() = data.matchedStub

    /** When the event was recorded, in milliseconds since the Unix epoch. */
    public val timestampMs: Long get() = data.timestampMs

    /** Id of the WebSocket or streamed reply. */
    public val stream: String? get() = string("stream")

    /** The request of a `request`, `webhook` or `webhookReply`. */
    public open val request: RecordedRequest? get() = null

    /** The status of a `response` or `webhookReply`. */
    public open val status: Int? get() = primitive("status")?.intOrNull

    /** Why a webhook got no status. */
    public val error: String? get() = string("error")

    /** As [RecordedRequest.binary]. */
    public val binary: Boolean? get() = data.binary

    /** The close code of a `close`. */
    public val code: Int? get() = primitive("code")?.intOrNull

    /** The close reason of a `close`. */
    public val reason: String? get() = string("reason")

    /** On a `close`, whether the connection or stream ended without completing. */
    public val aborted: Boolean? get() = primitive("aborted")?.booleanOrNull

    /** The SSE event name of a `chunk`. */
    public val eventName: String? get() = string("event")

    /** Why a body was not kept: `notRecorded` or `tooLarge`. */
    public val bodyDropped: String? get() = string("bodyDropped")

    /** The body of the request, message, reply or chunk, as [RecordedRequest.body]. */
    public fun body(): JsonElement = data.body()

    /** As [RecordedRequest.body] with a JSON pointer. */
    public fun body(pointer: String): JsonElement? = data.body(pointer)

    /** As [RecordedRequest.bodyBytes]. */
    public fun bodyBytes(): ByteArray = data.bodyBytes()

    private fun primitive(key: String): JsonPrimitive? = wire[key] as? JsonPrimitive

    private fun string(key: String): String? = primitive(key)?.contentOrNull

    override fun toString(): String =
        "#$seq $type $data" + status?.let { " $it" }.orEmpty() +
            " exchange=#$exchange" + stream?.let { " stream=$it" }.orEmpty()

    internal companion object {
        fun parse(journalJson: String): List<Event> =
            Json.parseToJsonElement(journalJson).jsonArray.map { of(it.jsonObject) }

        private fun of(wire: JsonObject): Event =
            when (wire.getValue("type").jsonPrimitive.content) {
                "request", "webhook" -> RequestEvent(wire)
                "response" -> ResponseEvent(wire)
                "webhookReply" -> WebhookReplyEvent(wire)
                "received", "sent", "chunk" -> MessageEvent(wire)
                "open", "close" -> ConnectionEvent(wire)
                else -> Event(wire)
            }
    }
}

/** A `request` the server received, or a `webhook` it is about to send. */
public class RequestEvent internal constructor(
    wire: JsonObject,
) : Event(wire) {
    override val request: RecordedRequest get() = data
}

/**
 * A `response`: the reply handed to the HTTP library, which does not prove the client got it. Its body is kept only
 * if the stub or server records responses.
 */
public class ResponseEvent internal constructor(
    wire: JsonObject,
) : Event(wire) {
    override val status: Int get() = checkNotNull(super.status) { "A response event without a status: $this" }
}

/** A `webhookReply`: what a webhook got back, with [status] or [error]. */
public class WebhookReplyEvent internal constructor(
    wire: JsonObject,
) : Event(wire) {
    /** The webhook as it was sent. */
    override val request: RecordedRequest get() = data
}

/** A WebSocket message, `received` or `sent`, or a `chunk` of a streamed reply. */
public class MessageEvent internal constructor(
    wire: JsonObject,
) : Event(wire) {
    /** The headers and query of the WebSocket handshake; `null` for a `chunk`. */
    public val handshake: RecordedRequest? get() = data.takeUnless { type == "chunk" }
}

/** A WebSocket `open` or `close`, or the `close` of a streamed reply. */
public class ConnectionEvent internal constructor(
    wire: JsonObject,
) : Event(wire) {
    /** The headers and query of the WebSocket handshake; `null` for the end of a streamed reply. */
    public val handshake: RecordedRequest? get() = data.takeUnless { it.headers.isEmpty() }
}
