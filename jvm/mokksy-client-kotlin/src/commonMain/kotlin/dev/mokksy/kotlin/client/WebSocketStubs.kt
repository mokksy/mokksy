package dev.mokksy.kotlin.client

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi
import kotlin.time.Duration

/**
 * What a WebSocket endpoint offers: the matchers select the handshake, [replyError] refuses it and [onOpen] answers.
 * Messaging is experimental in 1.0.
 */
public abstract class AbstractWebSocketStub<S : AbstractWebSocketStub<S>> internal constructor(
    client: MokksyClient,
    path: String,
) : PlainStub<S, RequestSpec>(client, path, "GET") {
    override fun spec(definition: Definition): RequestSpec = RequestSpec(definition)

    /**
     * Adds a header to the handshake response, such as the subprotocol the client asked for. A message has no handshake
     * to answer, so the result has no `onMessage`.
     */
    public fun replyHeader(
        name: String,
        value: String,
    ): WebSocketHandshakeStub {
        val next = WebSocketHandshakeStub(client, path)
        next.extend(this)
        return next.derive { it.copy(replyHeaders = it.replyHeaders + (name to value)) }
    }

    /** What to play once the connection is open. */
    public fun onOpen(): WebSocketOpen = WebSocketOpen(derive { it })
}

/**
 * A WebSocket endpoint.
 *
 * ```kotlin
 * mokksy.webSocket("/realtime").onOpen().reply(StreamScript().send(mapOf("type" to "session.created")))
 * mokksy.webSocket("/realtime").onMessage { body("/type", "ping") }.reply(StreamScript().send("pong"))
 * ```
 */
public class WebSocketStub internal constructor(
    client: MokksyClient,
    path: String,
) : AbstractWebSocketStub<WebSocketStub>(client, path) {
    override fun newInstance(): WebSocketStub = WebSocketStub(client, path)

    /** Answers the messages of connections whose handshake meets the matchers set so far; then match the message. */
    public fun onMessage(): WebSocketMessageStub = WebSocketMessageStub(client, path).also { it.extend(this) }

    /** [onMessage] with the message matchers: `onMessage { bodyContains("ping") }`. */
    public fun onMessage(block: RequestSpec.() -> Unit): WebSocketMessageStub = onMessage()(block)
}

/** A WebSocket endpoint with handshake response headers. */
public class WebSocketHandshakeStub internal constructor(
    client: MokksyClient,
    path: String,
) : AbstractWebSocketStub<WebSocketHandshakeStub>(client, path) {
    override fun newInstance(): WebSocketHandshakeStub = WebSocketHandshakeStub(client, path)
}

/** What answers once a WebSocket is open; the connection stays open unless the script closes or aborts it. */
public class WebSocketOpen internal constructor(
    private val stub: AbstractWebSocketStub<*>,
) {
    /** An empty script sends nothing. */
    public suspend infix fun reply(script: EndedScript): LiveStub<WebSocketConnection> = reply(script) {}

    public suspend fun reply(
        script: EndedScript,
        block: ReplyOptions.() -> Unit,
    ): LiveStub<WebSocketConnection> {
        val client = stub.client
        return stub.answerLive("websocket", ReplyOptions().apply(block), { WebSocketConnection(client, it) }) {
            putSteps("open", script.steps, script.chunkDelay)
        }
    }
}

/**
 * Answers WebSocket messages, from `webSocket(path).onMessage()`: the matchers see the handshake's path and headers,
 * with the message as body.
 */
public class WebSocketMessageStub internal constructor(
    client: MokksyClient,
    path: String,
) : Stub<WebSocketMessageStub, RequestSpec>(client, path, "GET") {
    override fun newInstance(): WebSocketMessageStub = WebSocketMessageStub(client, path)

    override fun spec(definition: Definition): RequestSpec = RequestSpec(definition)

    public suspend infix fun reply(script: EndedScript): RegisteredStub = reply(script) {}

    public suspend fun reply(
        script: EndedScript,
        block: ReplyOptions.() -> Unit,
    ): RegisteredStub =
        answer("websocketMessage", ReplyOptions().apply(block)) {
            putSteps("steps", script.steps, script.chunkDelay)
        }
}

/**
 * One open WebSocket of the server, returned by [LiveStub.awaitConnection]. Every method acts on this
 * connection only and throws [IllegalStateException] when the server rejects it, such as after it closed.
 *
 * ```kotlin
 * val realtime = mokksy.webSocket("/realtime").onOpen().reply(StreamScript())
 * val connection = realtime.awaitConnection(5.seconds)
 * connection.awaitMessage().body("/type")
 * connection.send(mapOf("type" to "done")).close(1000, "bye")
 * ```
 */
public class WebSocketConnection internal constructor(
    private val client: MokksyClient,
    public val id: String,
) {
    private var lastMessage = 0L

    /** Sends a text frame: a string as it is, a map or a list as JSON. */
    public suspend fun send(data: Any): WebSocketConnection = command("send") { put("data", jsonOf(data)) }

    /** Sends a binary frame. */
    @OptIn(ExperimentalEncodingApi::class)
    public suspend fun sendBytes(data: ByteArray): WebSocketConnection =
        command("send") { put("dataBase64", Base64.encode(data)) }

    /** Sends a close frame. */
    public suspend fun close() {
        command("close") {}
    }

    /** Sends a close frame with a code and, unless `null`, a reason. */
    public suspend fun close(
        code: Int,
        reason: String?,
    ) {
        command("close") { putCloseStatus(code, reason) }
    }

    /** Drops the connection without a close frame. */
    public suspend fun abort() {
        command("abort") {}
    }

    /** Returns the next message with the handshake metadata, sharing the cursor with [awaitMessageEvent]. */
    public suspend fun awaitMessage(): RecordedRequest = awaitMessage(DEFAULT_AWAIT)

    public suspend fun awaitMessage(timeout: Duration): RecordedRequest = awaitMessageEvent(timeout).data

    /**
     * The next message the client sent on this connection that this function has not returned yet, waiting for it.
     * Its [Event.body] is the message; read a binary one with [Event.bodyBytes]. Messages the
     * journal dropped to keep within its limits are skipped.
     * Make one call at a time on a connection: overlapping calls return the same message.
     *
     * @throws AssertionError listing the latest events when the timeout passes
     */
    public suspend fun awaitMessageEvent(): MessageEvent = awaitMessageEvent(DEFAULT_AWAIT)

    public suspend fun awaitMessageEvent(timeout: Duration): MessageEvent {
        val event = client.awaitEvent(EventQuery.messageReceived().stream(id).after(lastMessage), timeout)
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
        client.streamCommand(id, command.toString())
        return this
    }
}
