package dev.mokksy.kotlin.client

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.put

private const val OK = 200
private const val LAST_FINAL_STATUS = 599
private val contentlessStatuses = setOf(204, 205, 304)

// the server sends a string as it is, so any other primitive goes as its JSON text
private fun jsonBody(value: Any?): JsonElement {
    val json = jsonOf(value)
    return if (json is JsonPrimitive) JsonPrimitive(json.toString()) else json
}

/** A stub whose [replyError] is an ordinary HTTP response. */
public abstract class PlainStub<S : PlainStub<S, M>, M : RequestSpec> internal constructor(
    client: MokksyClient,
    path: String,
    method: String?,
) : Stub<S, M>(client, path, method) {
    /**
     * An error response; [HttpErrorReply.message] is sent as text, [HttpErrorReply.json] as the body.
     *
     * ```kotlin
     * mokksy.get("/payments") replyError(503) { message = "busy" }
     * ```
     */
    public suspend fun replyError(
        status: Int,
        block: HttpErrorReply.() -> Unit,
    ): RegisteredStub {
        val reply = HttpErrorReply().apply(block)
        require((reply.message == null) != (reply.json == null)) { "replyError takes one of message or json" }
        val body = reply.message?.let(::JsonPrimitive) ?: jsonBody(reply.json)
        return answerError("raw", status, reply) {
            put("status", status)
            put("body", body)
            if (reply.message != null) put("contentType", "text/plain")
        }
    }

    internal suspend fun raw(
        options: ReplyOptions,
        status: Int?,
        body: JsonElement?,
        contentType: String?,
    ): RegisteredStub {
        if (status != null) {
            require(status in OK..LAST_FINAL_STATUS) { "Expected a final HTTP status" }
            require(body == null || status !in contentlessStatuses) {
                "Status does not permit a response body: $status"
            }
        }
        return answer("raw", options) {
            if (status != null && status != OK) put("status", status)
            body?.let { put("body", it) }
            contentType?.let { put("contentType", it) }
        }
    }
}

/** An HTTP endpoint, e.g. `mokksy.get("/health") replyText "ok"`. */
public class HttpStub internal constructor(
    client: MokksyClient,
    private val verb: String,
    path: String,
) : PlainStub<HttpStub, RequestSpec>(client, path, verb) {
    override fun newInstance(): HttpStub = HttpStub(client, verb, path)

    override fun spec(definition: Definition): RequestSpec = RequestSpec(definition)

    /** A reply field by field. */
    public suspend infix fun reply(block: HttpReply.() -> Unit): RegisteredStub {
        val reply = HttpReply().apply(block)
        require(reply.status != null || reply.body != null || reply.headers.isNotEmpty()) {
            "Reply must have a status, body, or header"
        }
        return raw(reply, reply.status, reply.body?.let(::JsonPrimitive), null)
    }

    /** Replies with a 200 `text/plain` body. */
    public suspend infix fun replyText(body: String): RegisteredStub = replyText(body) {}

    /** As [replyText], with options such as the status. */
    public suspend fun replyText(
        body: String,
        block: HttpOptions.() -> Unit,
    ): RegisteredStub {
        val options = HttpOptions().apply(block)
        return raw(options, options.status, JsonPrimitive(body), "text/plain")
    }

    /** Replies with a 200 `application/json` body made from a native value. */
    public suspend infix fun replyJson(value: Any?): RegisteredStub = replyJson(value) {}

    /** As [replyJson], with options such as the status. */
    public suspend fun replyJson(
        value: Any?,
        block: HttpOptions.() -> Unit,
    ): RegisteredStub {
        val options = HttpOptions().apply(block)
        return raw(options, options.status, jsonBody(value), null)
    }

    /** Replies with a status and no body. */
    public suspend infix fun replyStatus(status: Int): RegisteredStub = replyStatus(status) {}

    /** As [replyStatus], with options. */
    public suspend fun replyStatus(
        status: Int,
        block: HeaderOptions.() -> Unit,
    ): RegisteredStub = raw(HeaderOptions().apply(block), status, null, null)
}
