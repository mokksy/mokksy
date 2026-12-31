package dev.mokksy.kotlin.client

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi
import kotlin.time.Duration

/** Streaming stub for any POST endpoint: a [StreamScript] or a [LiveStream] driven from the test. */
public class StreamStub internal constructor(
    server: MokksyServer,
    path: String,
) : Stub<StreamStub>(server, path) {
    /** Wire framing of the chunks. */
    public enum class Framing { SSE, NDJSON, RAW }

    override fun newInstance(): Stub<StreamStub> = StreamStub(server, path)

    public fun framing(value: Framing): StreamStub = derive { copy(framing = value) }

    public suspend fun replyScript(script: StreamScript): RegisteredStub {
        return send("stream") {
            putFraming()
            put("steps", JsonArray(script.steps))
        }
    }

    /** Holds the connection open; call [MokksyServer.awaitLiveStream] once the client has connected. */
    public suspend fun replyLive(): RegisteredStub {
        return send("live") { putFraming() }
    }

    private fun JsonObjectBuilder.putFraming() {
        val framing = definition.framing
        if (framing != Framing.SSE) put("framing", framing.name.lowercase())
    }
}

/**
 * Scripted stream: chunks, errors and aborts, each after its own delay.
 * `chunk("""{"n":1}""")` sends the text as is; use [chunkJson] for JSON payloads.
 *
 * On a WebSocket a chunk is a text frame, [chunkBytes] a binary one, [close] sends the close frame and [error] is
 * rejected: `StreamScript().chunk("hello").chunkBytes(audio).close(1000, "done")`.
 */
public class StreamScript {
    internal val steps = mutableListOf<JsonObject>()

    /** Sends [data] (SSE `data:` line, NDJSON line or raw bytes, depending on the framing). */
    public fun chunk(
        data: String,
        delay: Duration = Duration.ZERO,
    ): StreamScript = step("chunk", delay) { put("data", data) }

    /** Sends a JSON literal such as `{"n":1}` without re-quoting it. */
    public fun chunkJson(
        jsonLiteral: String,
        delay: Duration = Duration.ZERO,
    ): StreamScript = step("chunk", delay) { put("data", Json.parseToJsonElement(jsonLiteral)) }

    /** Sends [data] as it is; a binary frame on a WebSocket. */
    @OptIn(ExperimentalEncodingApi::class)
    public fun chunkBytes(
        data: ByteArray,
        delay: Duration = Duration.ZERO,
    ): StreamScript = step("chunk", delay) { put("dataBase64", Base64.encode(data)) }

    /** Closes a WebSocket, with a code and reason if given; later steps are never sent. HTTP streams reject it. */
    public fun close(
        code: Int? = null,
        reason: String? = null,
        delay: Duration = Duration.ZERO,
    ): StreamScript = step("close", delay) { putCloseStatus(code, reason) }

    /** Sends an error frame (SSE `event: error`) and keeps streaming. */
    public fun error(
        message: String,
        delay: Duration = Duration.ZERO,
    ): StreamScript = step("error", delay) { put("data", message) }

    /** Drops the connection mid-body; later steps are never sent. */
    public fun abort(delay: Duration = Duration.ZERO): StreamScript = step("abort", delay) {}

    private fun step(
        action: String,
        delay: Duration,
        member: JsonObjectBuilder.() -> Unit,
    ): StreamScript {
        steps +=
            buildJsonObject {
                put("action", action)
                member()
                if (delay.inWholeMilliseconds != 0L) put("delayMs", delay.inWholeMilliseconds)
            }
        return this
    }
}

/** An open connection held by a [StreamStub.replyLive] stub; chunks pushed here go straight to the client. */
public class LiveStream internal constructor(
    private val server: MokksyServer,
    public val id: String,
) {
    public suspend fun chunk(
        data: String,
        event: String? = null,
    ): LiveStream = command("chunk", JsonPrimitive(data), event)

    /** Sends an error frame (SSE `event: error`) and keeps the stream open. */
    public suspend fun error(message: String): LiveStream = command("error", JsonPrimitive(message))

    /** Ends the response body cleanly. */
    public suspend fun close() {
        command("close")
    }

    /** Drops the connection mid-body. */
    public suspend fun abort() {
        command("abort")
    }

    private suspend fun command(
        action: String,
        data: JsonElement? = null,
        event: String? = null,
    ): LiveStream {
        server.streamCommand(
            id,
            buildJsonObject {
                put("action", action)
                data?.let { put("data", it) }
                event?.let { put("event", it) }
            }.toString(),
        )
        return this
    }
}

internal fun JsonObjectBuilder.putCloseStatus(
    code: Int?,
    reason: String?,
) {
    code?.let { put("code", it) }
    reason?.let { put("reason", it) }
}
