package dev.mokksy.kotlin.client

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi
import kotlin.time.Duration

/**
 * A WebSocket endpoint: the matchers select the handshake, [replyError] refuses it.
 *
 * ```kotlin
 * mokksy.webSocket("/realtime")
 *     .onOpen(StreamScript().chunk("""{"type":"session.created"}"""))
 *     .replyWebSocket()
 * ```
 */
public class WebSocketStub internal constructor(
    server: MokksyServer,
    path: String,
) : Stub<WebSocketStub>(server, path, "GET") {
    override fun newInstance(): Stub<WebSocketStub> = WebSocketStub(server, path)

    /** What to play once the connection is open; it then stays open unless the script closes or aborts it. */
    public fun onOpen(script: StreamScript): WebSocketStub = derive { copy(openSteps = script.steps.toList()) }

    /**
     * Adds a header to the handshake response, such as the subprotocol the client asked for.
     *
     * ```kotlin
     * mokksy.webSocket("/realtime").replyHeader("Sec-WebSocket-Protocol", "realtime").replyWebSocket()
     * ```
     */
    public fun replyHeader(
        name: String,
        value: String,
    ): WebSocketStub = derive { copy(replyHeaders = replyHeaders + (name to value)) }

    /** Waits this long between the `open` steps. */
    public fun delayBetweenChunks(value: Duration): WebSocketStub = derive { copy(chunkDelay = value) }

    public suspend fun replyWebSocket(): RegisteredStub =
        send("websocket") {
            put("open", JsonArray(definition.openSteps))
            putChunkDelay(chunkDelay)
            putHeaders(definition.replyHeaders)
        }

    override suspend fun replyError(
        status: Int,
        body: String,
        contentType: String,
    ): RegisteredStub = raw(status, body, contentType, definition.replyHeaders)
}

/**
 * Answers WebSocket messages: the matchers see the handshake's path and headers, with the message as body.
 *
 * ```kotlin
 * mokksy.webSocketMessage("/realtime")
 *     .matchEquals("/type", "\"ping\"")
 *     .replyMessages(StreamScript().chunk("""{"type":"pong"}"""))
 * ```
 */
public class WebSocketMessageStub internal constructor(
    server: MokksyServer,
    path: String,
) : Stub<WebSocketMessageStub>(server, path, "GET") {
    override fun newInstance(): Stub<WebSocketMessageStub> = WebSocketMessageStub(server, path)

    /** Waits this long between the `steps`. */
    public fun delayBetweenChunks(value: Duration): WebSocketMessageStub =
        derive { copy(chunkDelay = value) }

    public suspend fun replyMessages(script: StreamScript): RegisteredStub =
        send("websocketMessage") {
            put("steps", JsonArray(script.steps))
            putChunkDelay(chunkDelay)
        }

    /**
     * A message has no HTTP response: script a `close` with a code instead.
     *
     * @throws UnsupportedOperationException always
     */
    override suspend fun replyError(
        status: Int,
        body: String,
        contentType: String,
    ): RegisteredStub =
        throw UnsupportedOperationException("A WebSocket message has no HTTP response; script a close instead")
}

/**
 * One open WebSocket of the server, returned by [MokksyServer.awaitWebSocket]. Every method acts on this
 * connection only and throws [IllegalStateException] when the server rejects it, such as after it closed.
 *
 * ```kotlin
 * val connection = mokksy.awaitWebSocket("/realtime", 5.seconds)
 * connection.awaitMessage().body("/type")
 * connection.send("""{"type":"done"}""").close(1000, "bye")
 * ```
 */
public class WebSocketConnection internal constructor(
    private val server: MokksyServer,
    public val id: String,
) {
    private var lastMessage = 0L

    /** Sends a text frame. */
    public suspend fun send(text: String): WebSocketConnection = command("chunk") { put("data", text) }

    /** Sends a binary frame. */
    @OptIn(ExperimentalEncodingApi::class)
    public suspend fun sendBytes(data: ByteArray): WebSocketConnection =
        command("chunk") { put("dataBase64", Base64.encode(data)) }

    /** Sends a close frame, with a code and reason if given. */
    public suspend fun close(
        code: Int? = null,
        reason: String? = null,
    ) {
        command("close") { putCloseStatus(code, reason) }
    }

    /** Drops the connection without a close frame. */
    public suspend fun abort() {
        command("abort") {}
    }

    /** Returns the next message with the handshake metadata, sharing the cursor with [awaitMessageEvent]. */
    public suspend fun awaitMessage(timeout: Duration = DEFAULT_AWAIT): RecordedRequest =
        awaitMessageEvent(timeout).data

    /**
     * The next message the client sent on this connection that this function has not returned yet, waiting for it.
     * Its [Event.body] is the message; read a binary one with [Event.bodyBytes]. Messages the
     * journal dropped to keep within its limits are skipped.
     * Make one call at a time on a connection: overlapping calls return the same message.
     *
     * @throws AssertionError listing the latest events when the timeout passes
     */
    public suspend fun awaitMessageEvent(timeout: Duration = DEFAULT_AWAIT): MessageEvent {
        val event = server.awaitEvent(EventQuery.messageReceived().stream(id).after(lastMessage), timeout)
        lastMessage = event.seq
        return event
    }

    private suspend fun command(
        action: String,
        members: JsonObjectBuilder.() -> Unit,
    ): WebSocketConnection {
        val command: JsonObject =
            buildJsonObject {
                put("action", action)
                members()
            }
        server.streamCommand(id, command.toString())
        return this
    }
}
