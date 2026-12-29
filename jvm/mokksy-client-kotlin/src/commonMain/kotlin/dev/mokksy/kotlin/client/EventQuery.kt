package dev.mokksy.kotlin.client

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.reflect.KClass
import kotlin.reflect.cast

private data class Criteria(
    val type: String? = null,
    val path: String? = null,
    val stubId: String? = null,
    val stream: String? = null,
    val exchange: Long? = null,
    val status: Int? = null,
    val afterSeq: Long = 0,
    val matchers: List<JsonObject> = emptyList(),
)

/**
 * Which events of the journal to look at; every condition must hold. Queries are immutable.
 * [E] is the type of the events the query returns.
 *
 * ```kotlin
 * val paid = EventQuery.request("/payments").matchEquals("/status", "\"paid\"")
 * mokksy.awaitEvent(paid, 5.seconds)
 * ```
 */
@Suppress("TooManyFunctions") // one per condition of the query endpoint and per event type
public class EventQuery<E : Event> private constructor(
    private val eventClass: KClass<E>,
    private val criteria: Criteria,
    private val conditions: List<(E) -> Boolean> = emptyList(),
) {
    internal val afterSeq: Long get() = criteria.afterSeq

    /** Only events on exactly this path, without the scope prefix. */
    public fun path(path: String): EventQuery<E> = with(criteria.copy(path = path))

    /** Only events served or sent by this stub. */
    public fun stub(stub: RegisteredStub): EventQuery<E> = with(criteria.copy(stubId = stub.id))

    /** Only events of the WebSocket or streamed reply with this [Event.stream] id. */
    public fun stream(id: String): EventQuery<E> = with(criteria.copy(stream = id))

    /** Only events of the same exchange as [event], such as the response to a request. */
    public fun exchange(event: Event): EventQuery<E> = with(criteria.copy(exchange = event.exchange))

    /** Only replies with this status; for [response] and [webhookReply]. */
    public fun status(status: Int): EventQuery<E> = with(criteria.copy(status = status))

    /** Only events recorded after this one. */
    public fun after(event: Event): EventQuery<E> = after(event.seq)

    internal fun after(seq: Long): EventQuery<E> = with(criteria.copy(afterSeq = seq))

    /** Requires the body value at [jsonPath] to equal the given JSON literal, as on a stub. */
    public fun matchEquals(
        jsonPath: String,
        jsonLiteral: String,
    ): EventQuery<E> = match(jsonPath, "equals", Json.parseToJsonElement(jsonLiteral))

    /** Requires the (stringified) body value at [jsonPath] to contain [text]. */
    public fun matchContains(
        jsonPath: String,
        text: String,
    ): EventQuery<E> = match(jsonPath, "contains", JsonPrimitive(text))

    /** Requires the body number at [jsonPath] to be within 1e-6 of [value]. */
    public fun matchNear(
        jsonPath: String,
        value: Double,
    ): EventQuery<E> = match(jsonPath, "near", JsonPrimitive(value))

    /**
     * Requires the event to pass [condition], for what the matchers cannot express. It runs in the test process,
     * so the server sends every event that meets the other conditions.
     *
     * ```kotlin
     * EventQuery.request("/payments").where { "idempotency-key" in it.request.headers }
     * ```
     */
    public fun where(condition: (E) -> Boolean): EventQuery<E> =
        EventQuery(eventClass, criteria, conditions + condition)

    private fun match(
        jsonPath: String,
        condition: String,
        value: JsonElement,
    ) = with(criteria.copy(matchers = criteria.matchers + matcher(jsonPath, condition, value)))

    private fun with(criteria: Criteria) = EventQuery(eventClass, criteria, conditions)

    internal fun filter(events: List<Event>): List<E> =
        events.map { eventClass.cast(it) }.filter { event -> conditions.all { condition -> condition(event) } }

    /** The request body of the query endpoint; `limit` 0 means no limit. */
    internal fun toJson(
        after: Long,
        limit: Int,
    ): String =
        buildJsonObject {
            put("afterSeq", after)
            // the server cannot apply a condition, so it must not cut the result short
            if (limit > 0 && conditions.isEmpty()) put("limit", limit)
            criteria.type?.let { put("type", it) }
            criteria.path?.let { put("path", it) }
            criteria.stubId?.let { put("stub", it) }
            criteria.stream?.let { put("stream", it) }
            criteria.exchange?.let { put("exchange", it) }
            criteria.status?.let { put("status", it) }
            if (criteria.matchers.isNotEmpty()) put("match", JsonArray(criteria.matchers))
        }.toString()

    override fun toString(): String =
        (criteria.type ?: "any event") +
            criteria.path?.let { " $it" }.orEmpty() +
            criteria.stream?.let { " on $it" }.orEmpty() +
            criteria.exchange?.let { " of exchange #$it" }.orEmpty() +
            criteria.status?.let { " with status $it" }.orEmpty() +
            criteria.stubId?.let { " served by $it" }.orEmpty() +
            (if (afterSeq == 0L) "" else " after #$afterSeq") +
            (if (criteria.matchers.isEmpty()) "" else " matching " + criteria.matchers.joinToString()) +
            if (conditions.isEmpty()) "" else " with a custom condition"

    public companion object {
        private fun <E : Event> of(
            eventClass: KClass<E>,
            type: String?,
        ) = EventQuery(eventClass, Criteria(type))

        /** Every event. */
        public fun any(): EventQuery<Event> = of(Event::class, null)

        /** Requests on exactly this path, without the scope prefix. */
        public fun request(path: String): EventQuery<RequestEvent> = of(RequestEvent::class, "request").path(path)

        /** Replies of the server. */
        public fun response(): EventQuery<ResponseEvent> = of(ResponseEvent::class, "response")

        /** WebSocket messages from the client. */
        public fun messageReceived(): EventQuery<MessageEvent> = of(MessageEvent::class, "received")

        /** WebSocket messages from the server. */
        public fun messageSent(): EventQuery<MessageEvent> = of(MessageEvent::class, "sent")

        /** Frames of streamed replies; recorded only when the stub or server records responses. */
        public fun streamChunk(): EventQuery<MessageEvent> = of(MessageEvent::class, "chunk")

        /** Opened WebSockets. */
        public fun connectionOpened(): EventQuery<ConnectionEvent> = of(ConnectionEvent::class, "open")

        /** Closed WebSockets and ended streamed replies. */
        public fun connectionClosed(): EventQuery<ConnectionEvent> = of(ConnectionEvent::class, "close")

        /** Webhooks the server sends. */
        public fun webhook(): EventQuery<RequestEvent> = of(RequestEvent::class, "webhook")

        /** What webhooks got back. */
        public fun webhookReply(): EventQuery<WebhookReplyEvent> = of(WebhookReplyEvent::class, "webhookReply")
    }
}
