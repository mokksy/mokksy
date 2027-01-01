package dev.mokksy.kotlin.client

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi
import kotlin.time.Duration

/**
 * A stub that answers with a stream: a script [T], or a live connection [C] the test drives.
 */
public abstract class StreamingStub<S : StreamingStub<S, T, C>, T, C> internal constructor(
    client: MokksyClient,
    path: String,
    method: String?,
) : PlainStub<S, RequestSpec>(client, path, method) {
    internal abstract val scriptKind: String
    internal abstract val liveKind: String

    internal abstract fun JsonObjectBuilder.putScript(script: T)

    internal abstract fun connection(
        client: MokksyClient,
        id: String,
    ): C

    internal open fun JsonObjectBuilder.putFraming() {
        // server-sent events have none to choose
    }

    override fun spec(definition: Definition): RequestSpec = RequestSpec(definition)

    public suspend infix fun replyScript(script: T): RegisteredStub = replyScript(script) {}

    public suspend fun replyScript(
        script: T,
        block: ReplyOptions.() -> Unit,
    ): RegisteredStub =
        answer(scriptKind, ReplyOptions().apply(block)) {
            putFraming()
            putScript(script)
        }

    /** Holds the connection open; [LiveStub.awaitConnection] returns it once the client has connected. */
    public suspend fun replyLive(): LiveStub<C> = replyLive {}

    public suspend fun replyLive(block: ReplyOptions.() -> Unit): LiveStub<C> {
        val owner = client
        return answerLive(liveKind, ReplyOptions().apply(block), { connection(owner, it) }) { putFraming() }
    }
}

/** A streaming stub for any POST endpoint, with NDJSON or raw framing; see [SseStub] for server-sent events. */
public class StreamStub internal constructor(
    client: MokksyClient,
    path: String,
) : StreamingStub<StreamStub, EndedScript, LiveStream>(client, path, "POST") {
    /** Wire framing of the chunks. */
    public enum class Framing { NDJSON, RAW }

    override val scriptKind: String get() = "stream"
    override val liveKind: String get() = "live"

    override fun newInstance(): StreamStub = StreamStub(client, path)

    /** How the data of the steps is framed; raw by default. */
    public fun framing(value: Framing): StreamStub = derive { it.copy(framing = value) }

    override fun JsonObjectBuilder.putScript(script: EndedScript) {
        putSteps("steps", script.steps, script.chunkDelay)
    }

    override fun JsonObjectBuilder.putFraming() {
        if (definition.framing != Framing.RAW) put("framing", definition.framing.name.lowercase())
    }

    override fun connection(
        client: MokksyClient,
        id: String,
    ): LiveStream = LiveStream(client, id)
}

/**
 * A server-sent events endpoint. It matches any HTTP method, so it serves both `EventSource` and APIs that stream over
 * POST. It matches any method, so restrict it with a matcher, such as `header("accept", "text/event-stream")`, when the
 * path also serves other requests.
 *
 * ```kotlin
 * mokksy.sse("/events") replyScript SseScript().send("hi") { id = "1" }
 * ```
 */
public class SseStub internal constructor(
    client: MokksyClient,
    path: String,
) : StreamingStub<SseStub, EndedSseScript, LiveSse>(client, path, null) {
    override val scriptKind: String get() = "sse"
    override val liveKind: String get() = "sse.live"

    override fun newInstance(): SseStub = SseStub(client, path)

    override fun JsonObjectBuilder.putScript(script: EndedSseScript) {
        putSteps("steps", script.steps, script.chunkDelay)
    }

    override fun connection(
        client: MokksyClient,
        id: String,
    ): LiveSse = LiveSse(client, id)
}

internal fun JsonObjectBuilder.putSteps(
    member: String,
    steps: List<JsonObject>,
    chunkDelay: Duration,
) {
    putMillis("chunkDelayMs", chunkDelay)
    put(member, JsonArray(steps))
}

/** When a script step is sent. */
@MokksyDsl
public open class StepOptions internal constructor() {
    /** Waits this long before the step. */
    public var delay: Duration = Duration.ZERO
}

/** The fields of one server-sent event besides its data. */
@MokksyDsl
public open class SseEvent internal constructor() {
    /** The `event:` name. */
    public var event: String? = null

    /** The `id:` field; an empty one resets the client's last event ID. */
    public var id: String? = null

    /** The `retry:` field, how long the client waits before it reconnects. */
    public var retry: Duration? = null

    internal fun JsonObjectBuilder.putEvent() {
        event?.let { put("event", it) }
        id?.let { put("id", it) }
        retry?.let { put("retryMs", it.toWireMillis("retry")) }
    }
}

/** An [SseEvent] of a script, which may wait before it is sent. */
public class SseStepOptions internal constructor() : SseEvent() {
    /** Waits this long before the step. */
    public var delay: Duration = Duration.ZERO
}

/** Options of [StreamScript.close]. */
public class CloseOptions internal constructor() : StepOptions() {
    public var code: Int? = null
    public var reason: String? = null
}

internal fun command(
    action: String,
    members: JsonObjectBuilder.() -> Unit = {},
): JsonObject =
    buildJsonObject {
        put("action", action)
        members()
    }

private fun step(
    action: String,
    delay: Duration,
    members: JsonObjectBuilder.() -> Unit = {},
): JsonObject =
    command(action) {
        members()
        putMillis("delayMs", delay)
    }

@OptIn(ExperimentalEncodingApi::class)
internal fun JsonObjectBuilder.putBytes(data: ByteArray) {
    put("dataBase64", Base64.encode(data))
}

/** A script after `close` or `abort`: ready to reply with, with no further steps. */
public open class EndedScript internal constructor(
    internal val steps: List<JsonObject>,
    internal val chunkDelay: Duration,
)

/**
 * Messages, errors and how it ends, each step after its own delay. Immutable: every step returns a new script.
 *
 * On a WebSocket [send] is a text frame, [sendBytes] a binary one, [close] sends the close frame and [error] and
 * [sendRaw] are rejected.
 *
 * ```kotlin
 * StreamScript().send("hello").sendBytes(audio).close { code = 1000 }
 * ```
 */
@Suppress("TooManyFunctions") // every step, with and without options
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
        block: StepOptions.() -> Unit,
    ): StreamScript = then("send", block) { put("data", jsonOf(data)) }

    /** Sends [data] as it is; a binary frame on a WebSocket. */
    public fun sendBytes(data: ByteArray): StreamScript = sendBytes(data) {}

    public fun sendBytes(
        data: ByteArray,
        block: StepOptions.() -> Unit,
    ): StreamScript = then("send", block) { putBytes(data) }

    /** Writes [data] without the framing, to break the protocol. A WebSocket rejects it. */
    public fun sendRaw(data: String): StreamScript = sendRaw(data) {}

    public fun sendRaw(
        data: String,
        block: StepOptions.() -> Unit,
    ): StreamScript = then("raw", block) { put("data", data) }

    /** As [sendRaw], with any bytes. */
    public fun sendRaw(data: ByteArray): StreamScript = sendRaw(data) {}

    public fun sendRaw(
        data: ByteArray,
        block: StepOptions.() -> Unit,
    ): StreamScript = then("raw", block) { putBytes(data) }

    /** Sends an error message and keeps streaming. A WebSocket rejects it. */
    public fun error(message: String): StreamScript = error(message) {}

    public fun error(
        message: String,
        block: StepOptions.() -> Unit,
    ): StreamScript = then("error", block) { put("data", message) }

    /** Closes a WebSocket. HTTP streams reject it. */
    public fun close(): EndedScript = close {}

    /** Closes a WebSocket with a code and reason. */
    public fun close(block: CloseOptions.() -> Unit): EndedScript {
        val options = CloseOptions().apply(block)
        val step = step("close", options.delay) { putCloseStatus(options.code, options.reason) }
        return EndedScript(steps + step, chunkDelay)
    }

    /** Drops the connection mid-body. */
    public fun abort(): EndedScript = abort {}

    public fun abort(block: StepOptions.() -> Unit): EndedScript = then("abort", block)

    private fun then(
        action: String,
        block: StepOptions.() -> Unit,
        members: JsonObjectBuilder.() -> Unit = {},
    ): StreamScript =
        StreamScript(steps + step(action, StepOptions().apply(block).delay, members), chunkDelay)
}

/** An SSE script after `abort`: ready to reply with, with no further steps. */
public open class EndedSseScript internal constructor(
    internal val steps: List<JsonObject>,
    internal val chunkDelay: Duration,
)

/**
 * Scripted server-sent events: events, comments, errors and raw bytes, each step after its own delay. Immutable: every
 * step returns a new script.
 *
 * ```kotlin
 * SseScript()
 *     .comment("keep-alive")
 *     .send(mapOf("text" to "Hel")) { event = "delta"; id = "1" }
 *     .sendRaw("data: {\"cut off") // broken on purpose
 *     .abort()
 * ```
 */
@Suppress("TooManyFunctions") // every step, with and without options
public class SseScript private constructor(
    steps: List<JsonObject>,
    chunkDelay: Duration,
) : EndedSseScript(steps, chunkDelay) {
    public constructor() : this(Duration.ZERO)

    /** A script that pauses [chunkDelay] between two steps. */
    public constructor(chunkDelay: Duration) : this(emptyList(), chunkDelay) {
        chunkDelay.toWireMillis("chunkDelay")
    }

    /** Sends an event whose data is a string as it is, or the JSON of a map or a list. */
    public fun send(data: Any): SseScript = send(data) {}

    public fun send(
        data: Any,
        block: SseStepOptions.() -> Unit,
    ): SseScript = event("send", block) { put("data", jsonOf(data)) }

    /** Sends an event whose data is these bytes. */
    public fun sendBytes(data: ByteArray): SseScript = sendBytes(data) {}

    public fun sendBytes(
        data: ByteArray,
        block: SseStepOptions.() -> Unit,
    ): SseScript = event("send", block) { putBytes(data) }

    /** Writes [data] as it is, outside any event, to break the protocol. */
    public fun sendRaw(data: String): SseScript = sendRaw(data) {}

    public fun sendRaw(
        data: String,
        block: StepOptions.() -> Unit,
    ): SseScript = then("raw", block) { put("data", data) }

    /** As [sendRaw], with any bytes. */
    public fun sendRaw(data: ByteArray): SseScript = sendRaw(data) {}

    public fun sendRaw(
        data: ByteArray,
        block: StepOptions.() -> Unit,
    ): SseScript = then("raw", block) { putBytes(data) }

    /** Writes [text] as comment lines, such as a keep-alive. */
    public fun comment(text: String): SseScript = comment(text) {}

    public fun comment(
        text: String,
        block: StepOptions.() -> Unit,
    ): SseScript = then("comment", block) { put("data", text) }

    /** Sends an `error` event and keeps streaming. */
    public fun error(message: String): SseScript = error(message) {}

    public fun error(
        message: String,
        block: SseStepOptions.() -> Unit,
    ): SseScript = event("error", block) { put("data", message) }

    /** Drops the connection mid-body. */
    public fun abort(): EndedSseScript = abort {}

    public fun abort(block: StepOptions.() -> Unit): EndedSseScript = then("abort", block)

    private fun event(
        action: String,
        block: SseStepOptions.() -> Unit,
        members: JsonObjectBuilder.() -> Unit,
    ): SseScript {
        val options = SseStepOptions().apply(block)
        val step =
            step(action, options.delay) {
                members()
                with(options) { putEvent() }
            }
        return SseScript(steps + step, chunkDelay)
    }

    private fun then(
        action: String,
        block: StepOptions.() -> Unit,
        members: JsonObjectBuilder.() -> Unit = {},
    ): SseScript = SseScript(steps + step(action, StepOptions().apply(block).delay, members), chunkDelay)
}

/** An open connection held by a live stub; what is sent here goes straight to the client. */
public open class LiveStream internal constructor(
    private val client: MokksyClient,
    public val id: String,
) {
    /** Sends a string as it is, or the JSON of a map or a list. */
    public open suspend fun send(data: Any): LiveStream = command(command("send") { put("data", jsonOf(data)) })

    /** Writes [data] without the framing, to break the protocol. */
    public open suspend fun sendRaw(data: String): LiveStream = command(command("raw") { put("data", data) })

    /** As [sendRaw], with any bytes. */
    public open suspend fun sendRaw(data: ByteArray): LiveStream = command(command("raw") { putBytes(data) })

    /** Sends an error message (an SSE `error` event on SSE) and keeps the stream open. */
    public open suspend fun error(message: String): LiveStream = command(command("error") { put("data", message) })

    /** Ends the response body cleanly. */
    public suspend fun close() {
        command(command("close"))
    }

    /** Drops the connection mid-body. */
    public suspend fun abort() {
        command(command("abort"))
    }

    internal suspend fun command(command: JsonObject): LiveStream {
        client.streamCommand(id, command.toString())
        return this
    }
}

/** An open SSE connection: a [LiveStream] that also takes event fields and comments. */
public class LiveSse internal constructor(
    client: MokksyClient,
    id: String,
) : LiveStream(client, id) {
    override suspend fun send(data: Any): LiveSse = apply { super.send(data) }

    /** Sends an event with its name, ID or retry time. */
    public suspend fun send(
        data: Any,
        block: SseEvent.() -> Unit,
    ): LiveSse = event("send", block) { put("data", jsonOf(data)) }

    override suspend fun sendRaw(data: String): LiveSse = apply { super.sendRaw(data) }

    override suspend fun sendRaw(data: ByteArray): LiveSse = apply { super.sendRaw(data) }

    override suspend fun error(message: String): LiveSse = apply { super.error(message) }

    /** As [error], with the event's name, ID or retry time. */
    public suspend fun error(
        message: String,
        block: SseEvent.() -> Unit,
    ): LiveSse = event("error", block) { put("data", message) }

    /** Writes [text] as comment lines, such as a keep-alive. */
    public suspend fun comment(text: String): LiveSse = apply { command(command("comment") { put("data", text) }) }

    private suspend fun event(
        action: String,
        block: SseEvent.() -> Unit,
        members: JsonObjectBuilder.() -> Unit,
    ): LiveSse =
        apply {
            val event = SseEvent().apply(block)
            command(
                command(action) {
                    members()
                    with(event) { putEvent() }
                },
            )
        }
}

internal fun JsonObjectBuilder.putCloseStatus(
    code: Int?,
    reason: String?,
) {
    code?.let { put("code", it) }
    reason?.let { put("reason", it) }
}
