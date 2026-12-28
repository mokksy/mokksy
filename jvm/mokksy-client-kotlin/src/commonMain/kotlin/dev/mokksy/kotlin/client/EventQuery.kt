package dev.mokksy.kotlin.client

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * Which events of the journal to look at; every condition must hold. Queries are immutable.
 *
 * ```kotlin
 * val paid = EventQuery.request("/payments").matchEquals("/status", "\"paid\"")
 * mokksy.awaitEvent(paid, 5.seconds)
 * ```
 */
@Suppress("LongParameterList") // one per condition of the query endpoint, all defaulted
public class EventQuery private constructor(
    private val type: String? = null,
    private val path: String? = null,
    private val stubId: String? = null,
    private val stream: String? = null,
    internal val afterSeq: Long = 0,
    private val matchers: List<JsonObject> = emptyList(),
    private val conditions: List<(Event) -> Boolean> = emptyList(),
) {
    /** Only events served by this stub. */
    public fun stub(stub: RegisteredStub): EventQuery =
        EventQuery(type, path, stub.id, stream, afterSeq, matchers, conditions)

    /** Only events recorded after this one. */
    public fun after(event: Event): EventQuery =
        EventQuery(type, path, stubId, stream, event.seq, matchers, conditions)

    /** Requires the body value at [jsonPath] to equal the given JSON literal, as on a stub. */
    public fun matchEquals(
        jsonPath: String,
        jsonLiteral: String,
    ): EventQuery = match(jsonPath, "equals", Json.parseToJsonElement(jsonLiteral))

    /** Requires the (stringified) body value at [jsonPath] to contain [text]. */
    public fun matchContains(
        jsonPath: String,
        text: String,
    ): EventQuery = match(jsonPath, "contains", JsonPrimitive(text))

    /** Requires the body number at [jsonPath] to be within 1e-6 of [value]. */
    public fun matchNear(
        jsonPath: String,
        value: Double,
    ): EventQuery = match(jsonPath, "near", JsonPrimitive(value))

    /**
     * Requires the event to pass [condition], for what the matchers cannot express. It runs in the test process,
     * so the server sends every event that meets the other conditions.
     *
     * ```kotlin
     * EventQuery.request("/payments").where { "idempotency-key" in it.request.headers }
     * ```
     */
    public fun where(condition: (Event) -> Boolean): EventQuery =
        EventQuery(type, path, stubId, stream, afterSeq, matchers, conditions + condition)

    private fun match(
        jsonPath: String,
        condition: String,
        value: JsonElement,
    ) = EventQuery(type, path, stubId, stream, afterSeq, matchers + matcher(jsonPath, condition, value), conditions)

    internal fun filter(events: List<Event>): List<Event> =
        events.filter { event -> conditions.all { condition -> condition(event) } }

    /** The request body of the query endpoint; `limit` 0 means no limit. */
    internal fun toJson(
        after: Long,
        limit: Int,
    ): String =
        buildJsonObject {
            put("afterSeq", after)
            // the server cannot apply a condition, so it must not cut the result short
            if (limit > 0 && conditions.isEmpty()) put("limit", limit)
            type?.let { put("type", it) }
            path?.let { put("path", it) }
            stubId?.let { put("stub", it) }
            stream?.let { put("stream", it) }
            if (matchers.isNotEmpty()) put("match", JsonArray(matchers))
        }.toString()

    override fun toString(): String =
        (stream?.let { "message received on $it" } ?: path?.let { "request $it" } ?: "any event") +
            stubId?.let { " served by $it" }.orEmpty() +
            (if (afterSeq == 0L) "" else " after #$afterSeq") +
            (if (matchers.isEmpty()) "" else " matching " + matchers.joinToString()) +
            if (conditions.isEmpty()) "" else " with a custom condition"

    public companion object {
        /** Messages received on the WebSocket [stream], after the event [afterSeq]. */
        internal fun received(
            stream: String,
            afterSeq: Long,
        ): EventQuery = EventQuery("received", stream = stream, afterSeq = afterSeq)

        /** Every event. */
        public fun any(): EventQuery = EventQuery()

        /** Requests on exactly this path, without the scope prefix. */
        public fun request(path: String): EventQuery = EventQuery("request", path)
    }
}
