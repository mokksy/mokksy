package dev.mokksy.kotlin.client

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi

private val BAD_ESCAPE = Regex("~(?![01])")
private val ARRAY_INDEX = Regex("0|[1-9][0-9]{0,8}")

/**
 * A request in the server's journal, as returned by [MokksyServer.requests], [MokksyServer.unmatchedRequests] and
 * [RegisteredStub.requests].
 *
 * ```kotlin
 * val request = weather.requests().single()
 * request.body("/model") shouldBe JsonPrimitive("gpt-6-luna")
 * val messages = Json.decodeFromJsonElement<List<Message>>(request.body("/messages")!!)
 * ```
 */
public class RecordedRequest internal constructor(
    wire: JsonObject,
) {
    public val method: String = wire.getValue("method").jsonPrimitive.content
    public val path: String = wire.getValue("path").jsonPrimitive.content

    /** The request headers by name. */
    public val headers: Map<String, String> =
        (wire["headers"] as? JsonObject).orEmpty().mapValues { it.value.jsonPrimitive.content }

    /** The query string without `?`; `null` if the request had none. */
    public val query: String? = wire.string("query")

    /** The scope the request was sent to; `null` for the whole server. */
    public val scope: String? = wire.string("scope")

    /** Id of the stub that served the request; `null` if none did. */
    public val matchedStub: String? = wire.string("matchedStub")

    /** For an unmatched request, the stub that came closest; `null` if none met any condition. */
    public val closestStub: ClosestStub? =
        (wire["closestStub"] as? JsonObject)?.let { closest ->
            ClosestStub(
                id = closest.getValue("id").jsonPrimitive.content,
                name = closest.string("name"),
                failed = (closest["failed"] as? JsonArray).orEmpty().map { it.jsonPrimitive.content },
            )
        }

    /** When the server received the request, in milliseconds since the Unix epoch. */
    public val receivedAtMs: Long = wire.getValue("receivedAtMs").jsonPrimitive.long

    /** Whether a WebSocket message was a binary frame rather than a text one; `null` for anything else. */
    public val binary: Boolean? = (wire["binary"] as? JsonPrimitive)?.booleanOrNull

    private val body: JsonElement = wire["body"] ?: JsonNull
    private val bodyText: String? = wire.string("bodyText")
    private val bodyBase64: String? = wire.string("bodyBase64")

    /** The body exactly as received, also a binary WebSocket message; empty without a body. */
    @OptIn(ExperimentalEncodingApi::class)
    public fun bodyBytes(): ByteArray = bodyBase64?.let { Base64.decode(it) } ?: bodyText.orEmpty().encodeToByteArray()

    /** The whole body; [JsonNull] for a request without a body. Decode it with `Json.decodeFromJsonElement<T>()`. */
    public fun body(): JsonElement = body

    /**
     * The body value at an [RFC 6901](https://www.rfc-editor.org/rfc/rfc6901) JSON pointer, such as
     * `body("/messages/0/content")`: [JsonNull] for JSON null, `null` for a missing path, an invalid escape or an
     * invalid array index.
     *
     * @throws IllegalArgumentException for a nonempty pointer without a leading `/`
     */
    public fun body(pointer: String): JsonElement? {
        if (pointer.isEmpty()) return body
        require(pointer.startsWith("/")) { "Not a JSON pointer: \"$pointer\"" }
        return pointer.substring(1).split("/").fold<String, JsonElement?>(body) { value, token -> value?.child(token) }
    }

    override fun toString(): String = "$method $path" + if (query.isNullOrEmpty()) "" else "?$query"

    internal companion object {
        private const val EXCERPT_LENGTH = 200

        /** Parses a journal answer of the server, a JSON array of entries. */
        fun parse(journalJson: String): List<RecordedRequest> =
            Json.parseToJsonElement(journalJson).jsonArray.map { RecordedRequest(it.jsonObject) }

        /** One `METHOD path` line per request, each followed by the conditions its closest stub failed. */
        fun describeMisses(requests: List<RecordedRequest>): String =
            requests.joinToString("\n") { request ->
                // a message is told apart by its text, not by the handshake's method and path
                val message = request.binary?.let { " " + excerpt(request.bodyText) }.orEmpty()
                val failed = request.closestStub?.failed.orEmpty().map { "    - $it" }
                (listOf("  $request$message") + failed).joinToString("\n")
            }

        private fun excerpt(text: String?): String =
            when {
                text == null -> "<binary>"
                text.length <= EXCERPT_LENGTH -> text
                else -> text.take(EXCERPT_LENGTH) + "…"
            }
    }
}

private fun JsonObject.string(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull

/** One RFC 6901 reference token; `null` for an invalid escape, a missing key or an invalid array index. */
private fun JsonElement.child(token: String): JsonElement? {
    if (BAD_ESCAPE.containsMatchIn(token)) return null
    val key = token.replace("~1", "/").replace("~0", "~")
    return when (this) {
        is JsonArray -> key.takeIf { ARRAY_INDEX.matches(it) }?.let { getOrNull(it.toInt()) }
        is JsonObject -> this[key]
        else -> null
    }
}
