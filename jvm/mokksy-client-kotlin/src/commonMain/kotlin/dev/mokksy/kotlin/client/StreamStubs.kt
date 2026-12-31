package dev.mokksy.kotlin.client

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi
import kotlin.time.Duration

/** Streaming stub for any POST endpoint: a [StreamScript] or a [LiveStream] driven from the test. */
public class StreamStub internal constructor(
    client: MokksyClient,
    path: String,
) : PlainStub<StreamStub, RequestSpec>(client, path, "POST") {
    /** Wire framing of the chunks. */
    public enum class Framing { SSE, NDJSON, RAW }

    override fun newInstance(): StreamStub = StreamStub(client, path)

    override fun spec(definition: Definition): RequestSpec = RequestSpec(definition)

    public fun framing(value: Framing): StreamStub = derive { it.copy(framing = value) }

    public suspend infix fun replyScript(script: EndedScript): RegisteredStub = replyScript(script) {}

    public suspend fun replyScript(
        script: EndedScript,
        block: ReplyOptions.() -> Unit,
    ): RegisteredStub =
        answer("stream", ReplyOptions().apply(block)) {
            putFraming()
            putMillis("chunkDelayMs", script.chunkDelay)
            put("steps", JsonArray(script.steps))
        }

    /** Holds the connection open; call [MokksyClient.awaitLiveStream] once the client has connected. */
    public suspend fun replyLive(): RegisteredStub = replyLive {}

    public suspend fun replyLive(block: ReplyOptions.() -> Unit): RegisteredStub =
        answer("live", ReplyOptions().apply(block)) { putFraming() }

    private fun JsonObjectBuilder.putFraming() {
        val framing = definition.framing
        if (framing != Framing.SSE) put("framing", framing.name.lowercase())
    }
}

/** When a script step is sent. */
@MokksyDsl
public open class StepOptions internal constructor() {
    /** Waits this long before the step. */
    public var delay: Duration = Duration.ZERO
}

/** Options of [StreamScript.send]. */
public class SendOptions internal constructor() : StepOptions() {
    /** The SSE event name. */
    public var event: String? = null
}

/** Options of [StreamScript.close]. */
public class CloseOptions internal constructor() : StepOptions() {
    public var code: Int? = null
    public var reason: String? = null
}

/** A script after `close` or `abort`: ready to reply with, with no further steps. */
public open class EndedScript internal constructor(
    internal val steps: List<JsonObject>,
    internal val chunkDelay: Duration,
)

/**
 * Messages, errors and how it ends, each step after its own delay. Immutable: every step returns a new script.
 *
 * On a WebSocket [send] is a text frame, [sendBytes] a binary one, [close] sends the close frame and [error] is
 * rejected.
 *
 * ```kotlin
 * StreamScript().send("hello").sendBytes(audio).close { code = 1000 }
 * ```
 */
public class StreamScript private constructor(
    steps: List<JsonObject>,
    chunkDelay: Duration,
) : EndedScript(steps, chunkDelay) {
    public constructor() : this(Duration.ZERO)

    /** A script that pauses [chunkDelay] between two steps. */
    public constructor(chunkDelay: Duration) : this(emptyList(), chunkDelay) {
        chunkDelay.toWireMillis("chunkDelay")
    }

    /** Sends a string as it is, or the JSON of a map or a list. */
    public fun send(data: Any): StreamScript = send(data) {}

    public fun send(
        data: Any,
        block: SendOptions.() -> Unit,
    ): StreamScript {
        val options = SendOptions().apply(block)
        return step("send", options) {
            put("data", jsonOf(data))
            options.event?.let { put("event", it) }
        }
    }

    /** Sends [data] as it is; a binary frame on a WebSocket. */
    public fun sendBytes(data: ByteArray): StreamScript = sendBytes(data) {}

    @OptIn(ExperimentalEncodingApi::class)
    public fun sendBytes(
        data: ByteArray,
        block: StepOptions.() -> Unit,
    ): StreamScript = step("send", StepOptions().apply(block)) { put("dataBase64", Base64.encode(data)) }

    /** Sends an error frame (SSE `event: error`) and keeps streaming. */
    public fun error(message: String): StreamScript = error(message) {}

    public fun error(
        message: String,
        block: StepOptions.() -> Unit,
    ): StreamScript = step("error", StepOptions().apply(block)) { put("data", message) }

    /** Closes a WebSocket. HTTP streams reject it. */
    public fun close(): EndedScript = close {}

    /** Closes a WebSocket with a code and reason. */
    public fun close(block: CloseOptions.() -> Unit): EndedScript {
        val options = CloseOptions().apply(block)
        return step("close", options) { putCloseStatus(options.code, options.reason) }
    }

    /** Drops the connection mid-body. */
    public fun abort(): EndedScript = abort {}

    public fun abort(block: StepOptions.() -> Unit): EndedScript = step("abort", StepOptions().apply(block)) {}

    private fun step(
        action: String,
        options: StepOptions,
        members: JsonObjectBuilder.() -> Unit,
    ): StreamScript {
        val step =
            buildJsonObject {
                put("action", action)
                members()
                putMillis("delayMs", options.delay)
            }
        return StreamScript(steps + step, chunkDelay)
    }
}

/** An open connection held by a [StreamStub.replyLive] stub; messages sent here go straight to the client. */
public class LiveStream internal constructor(
    private val client: MokksyClient,
    public val id: String,
) {
    /** Sends a string as it is, or the JSON of a map or a list. */
    public suspend fun send(data: Any): LiveStream = command("send", jsonOf(data), null)

    /** Sends [data] with an SSE event name. */
    public suspend fun send(
        data: Any,
        event: String,
    ): LiveStream = command("send", jsonOf(data), event)

    /** Sends an error frame (SSE `event: error`) and keeps the stream open. */
    public suspend fun error(message: String): LiveStream = command("error", jsonOf(message), null)

    /** Ends the response body cleanly. */
    public suspend fun close() {
        command("close", null, null)
    }

    /** Drops the connection mid-body. */
    public suspend fun abort() {
        command("abort", null, null)
    }

    private suspend fun command(
        action: String,
        data: JsonElement?,
        event: String?,
    ): LiveStream {
        client.streamCommand(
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
