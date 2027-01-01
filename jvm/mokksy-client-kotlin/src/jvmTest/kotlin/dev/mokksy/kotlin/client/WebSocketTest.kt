package dev.mokksy.kotlin.client

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.collections.shouldBeIn
import io.kotest.matchers.comparables.shouldBeGreaterThanOrEqualTo
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.ktor.client.HttpClient
import io.ktor.client.plugins.websocket.DefaultClientWebSocketSession
import io.ktor.client.plugins.websocket.WebSockets
import io.ktor.client.plugins.websocket.webSocket
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.preparePost
import io.ktor.client.statement.bodyAsText
import io.ktor.websocket.Frame
import io.ktor.websocket.readText
import io.ktor.websocket.send
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.serialization.json.JsonPrimitive
import org.junit.jupiter.api.Test
import kotlin.coroutines.CoroutineContext
import kotlin.random.Random
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

internal class WebSocketTest {
    private val path = "/ws-${Random.nextLong().toULong()}"

    private suspend fun withSocket(
        stubs: suspend (MokksyScope) -> Unit,
        block: suspend DefaultClientWebSocketSession.(MokksyScope) -> Unit,
    ) {
        Mokksy.shared().withScope { mokksy ->
            stubs(mokksy)
            HttpClient { install(WebSockets) }.use { http ->
                http.webSocket(mokksy.baseUrl().replaceFirst("http", "ws") + path) { block(mokksy) }
            }
        }
    }

    /** `text:…`, `binary:…` or `close:code reason`. */
    private suspend fun DefaultClientWebSocketSession.next(): String {
        val frame = incoming.receiveCatching().getOrNull()
        return when (frame) {
            is Frame.Text -> "text:${frame.readText()}"
            is Frame.Binary -> "binary:${frame.data.decodeToString()}"
            is Frame.Close, null -> closeReason.await().let { "close:${it?.code} ${it?.message}" }
            else -> "other:$frame"
        }
    }

    @Test
    suspend fun `open script plays text, binary and close`() {
        // [CLIENT-84]
        lateinit var stub: RegisteredStub
        withSocket({ mokksy ->
            stub =
                mokksy
                    .webSocket(path)
                    .onOpen()
                    .reply(
                        StreamScript().send("hello").sendBytes("raw".encodeToByteArray()).close {
                            code = 4001
                            reason = "done"
                        },
                    )
        }) {
            next() shouldBe "text:hello"
            next() shouldBe "binary:raw"
            next() shouldBe "close:4001 done"
            stub.verify(1)
        }
    }

    @Test
    suspend fun `chunkDelay spaces the steps`() {
        // [CLIENT-84]
        Mokksy.shared().withScope { mokksy ->
            mokksy
                .webSocket(path)
                .onOpen()
                .reply(StreamScript(200.milliseconds).send("a").send("b"))
            HttpClient { install(WebSockets) }.use { http ->
                http.webSocket(mokksy.baseUrl().replaceFirst("http", "ws") + path) {
                    incoming.receive()
                    // between the frames, not since connecting; less than the delay, as the first may be read late
                    val first = TimeSource.Monotonic.markNow()
                    incoming.receive()
                    first.elapsedNow() shouldBeGreaterThanOrEqualTo 150.milliseconds
                }
            }
        }
    }

    @Test
    suspend fun `unexpected messages fail verification`() {
        // [CLIENT-87]
        lateinit var realtime: LiveStub<WebSocketConnection>
        withSocket({ mokksy ->
            realtime = mokksy.webSocket(path).onOpen().reply(StreamScript())
            mokksy
                .webSocket(
                    path,
                ).onMessage { bodyContains("ping") }
                .reply(StreamScript().send("pong"))
        }) { mokksy ->
            val connection = realtime.awaitConnection(5.seconds)
            send("ping")
            connection.awaitMessage()
            mokksy.verifyNoUnexpectedMessages()

            send("surprise")
            connection.awaitMessage()

            val failure =
                shouldThrow<AssertionError> { mokksy.verifyNoUnexpectedMessages() }
                    .message
            failure shouldContain "Unexpected messages"
            failure shouldContain "surprise"
        }
    }

    @Test
    suspend fun `replyHeader is sent with a refused handshake`() {
        // [CLIENT-84]
        Mokksy.shared().withScope { mokksy ->
            mokksy.webSocket(path).replyHeader("WWW-Authenticate", "Bearer").replyError(401) {
                message =
                    "no"
            }
            HttpClient().use { http ->
                http.get(mokksy.baseUrl() + path).headers["WWW-Authenticate"] shouldBe "Bearer"
            }
        }
    }

    @Test
    suspend fun `replyHeader chooses the subprotocol`() {
        // [CLIENT-84]
        Mokksy.shared().withScope { mokksy ->
            mokksy
                .webSocket(
                    path,
                ).replyHeader("Sec-WebSocket-Protocol", "realtime")
                .onOpen()
                .reply(StreamScript())
            HttpClient { install(WebSockets) }.use { http ->
                http.webSocket(
                    mokksy.baseUrl().replaceFirst("http", "ws") + path,
                    request = { header("Sec-WebSocket-Protocol", "realtime") },
                ) {
                    call.response.headers["Sec-WebSocket-Protocol"] shouldBe "realtime"
                }
            }
        }
    }

    @Test
    suspend fun `message stubs answer once and are verified`() {
        // [CLIENT-84, SRV-171, SRV-176]
        lateinit var first: RegisteredStub
        lateinit var rest: RegisteredStub
        withSocket({ mokksy ->
            mokksy.webSocket(path).onOpen().reply(StreamScript())
            first =
                mokksy
                    .webSocket(
                        path,
                    ).onMessage { bodyContains("ping") }
                    .once()
                    .reply(StreamScript().send("first"))
            rest =
                mokksy
                    .webSocket(
                        path,
                    ).onMessage { bodyContains("ping") }
                    .reply(StreamScript().send("again"))
        }) {
            send("ping 1")
            next() shouldBe "text:first"
            send("ping 2")
            next() shouldBe "text:again"

            first.verify(1)
            rest.awaitRequests(1)
            rest.requests().single().body() shouldBe JsonPrimitive("ping 2")
        }
    }

    @Test
    suspend fun `verification failure lists the messages that came close`() {
        // [CLIENT-34, SRV-143]
        lateinit var stub: RegisteredStub
        lateinit var realtime: LiveStub<WebSocketConnection>
        withSocket({ mokksy ->
            realtime = mokksy.webSocket(path).onOpen().reply(StreamScript())
            stub =
                mokksy
                    .webSocket(
                        path,
                    ).onMessage { bodyContains("ping") }
                    .reply(StreamScript().send("pong"))
        }) { _ ->
            send("pang")
            realtime.awaitConnection(5.seconds).awaitMessage()

            val failure = shouldThrow<AssertionError> { stub.verify(1) }

            failure.message shouldContain "Unmatched requests that came closest"
            failure.message shouldContain "ping"
        }
    }

    @Test
    suspend fun `connection sends and awaits messages in order`() {
        // [CLIENT-80, CLIENT-85, CLIENT-86]
        lateinit var realtime: LiveStub<WebSocketConnection>
        withSocket({ realtime = it.webSocket(path).onOpen().reply(StreamScript()) }) { mokksy ->
            send("""{"n":1}""")
            send(Frame.Binary(true, byteArrayOf(0, -1)))
            val connection = realtime.awaitConnection(5.seconds)

            val text: RecordedRequest = connection.awaitMessage()
            text.body("/n") shouldBe JsonPrimitive(1)
            text.binary shouldBe false
            val binary = connection.awaitMessageEvent(5.seconds)
            binary.bodyBytes().toList() shouldBe listOf<Byte>(0, -1)
            binary.binary shouldBe true
            binary.handshake?.path shouldBe binary.path
            binary.stream shouldBe connection.id
            // the handshake request and `open` have no frame
            mokksy.events(EventQuery.any()).map { it.binary } shouldBe
                listOf(null, null, false, true)
            val failure = shouldThrow<AssertionError> { connection.awaitMessage(100.milliseconds) }
            failure.message shouldContain "exchange=#${binary.exchange} stream=${connection.id}"

            connection.send("hi").sendBytes("raw".encodeToByteArray()).close(4002, "bye")
            next() shouldBe "text:hi"
            next() shouldBe "binary:raw"
            next() shouldBe "close:4002 bye"
            shouldThrow<IllegalStateException> { connection.send("late") }
        }
    }

    @Test
    suspend fun `each open connection is handed out once, oldest first`() {
        // [CLIENT-85]
        lateinit var realtime: LiveStub<WebSocketConnection>
        withSocket({ realtime = it.webSocket(path).onOpen().reply(StreamScript()) }) { mokksy ->
            HttpClient { install(WebSockets) }.use { http ->
                http.webSocket(mokksy.baseUrl().replaceFirst("http", "ws") + path) {
                    this@withSocket.send("older")
                    send("newer")
                    val first = realtime.awaitConnection(5.seconds)
                    val second = realtime.awaitConnection(5.seconds)

                    first.awaitMessage().body() shouldBe JsonPrimitive("older")
                    second.awaitMessage().body() shouldBe JsonPrimitive("newer")
                    shouldThrow<IllegalStateException> {
                        realtime.awaitConnection(
                            100.milliseconds,
                        )
                    }
                }
            }
        }
    }

    @Test
    suspend fun `connection closes without a code`() {
        // [CLIENT-85]
        lateinit var realtime: LiveStub<WebSocketConnection>
        withSocket({ realtime = it.webSocket(path).onOpen().reply(StreamScript()) }) { _ ->
            realtime.awaitConnection(5.seconds).close()

            // a close frame without a code
            next() shouldBe "close:1005 "
        }
    }

    @Test
    suspend fun `connection aborts without a close frame`() {
        // [CLIENT-85]
        lateinit var realtime: LiveStub<WebSocketConnection>
        withSocket({ realtime = it.webSocket(path).onOpen().reply(StreamScript()) }) { _ ->
            realtime.awaitConnection(5.seconds).abort()

            incoming.receiveCatching().getOrNull() shouldBe null
            // 1006: dropped without a close frame
            closeReason.await()?.code?.toInt() shouldBeIn listOf(null, 1006)
        }
    }

    @Test
    suspend fun `awaiting a connection ignores other stubs and times out`() {
        // [CLIENT-85, CLIENT-62]
        Mokksy.shared().withScope { mokksy ->
            val stream = mokksy.stream(path).replyLive()
            val realtime = mokksy.webSocket(path).onOpen().reply(StreamScript())
            HttpClient().use { http ->
                coroutineScope {
                    val body =
                        async {
                            http
                                .preparePost(
                                    mokksy.baseUrl() + path,
                                ).execute { it.bodyAsText() }
                        }
                    val live = stream.awaitConnection(5.seconds)

                    val failure =
                        shouldThrow<IllegalStateException> {
                            realtime.awaitConnection(
                                200.milliseconds,
                            )
                        }

                    failure.message shouldContain "No connection of stub ${realtime.id}"
                    live.close()
                    body.await()
                }
            }
        }
    }

    @Test
    suspend fun `HTTP only features fail`() {
        // [CLIENT-84]
        val error = StreamScript().error("boom")
        Mokksy.shared().withScope { mokksy ->
            shouldThrow<IllegalStateException> { mokksy.webSocket(path).onOpen().reply(error) }
                .message shouldContain "no WebSocket form"
            shouldThrow<IllegalStateException> { mokksy.webSocket(path).onMessage().reply(error) }
                .message shouldContain "no WebSocket form"
        }
    }

    @Test
    suspend fun `a cancelled awaitConnection leaves the connection for the next one`() {
        // [CLIENT-85]
        // holds back every resumption, to cancel between the claim and the caller receiving it
        val held = Channel<Runnable>(Channel.UNLIMITED)
        val dispatcher =
            object : CoroutineDispatcher() {
                override fun dispatch(
                    context: CoroutineContext,
                    block: Runnable,
                ) {
                    held.trySend(block)
                }
            }
        coroutineScope {
            lateinit var realtime: LiveStub<WebSocketConnection>
            lateinit var waiting: Deferred<WebSocketConnection>
            withSocket({
                realtime = it.webSocket(path).onOpen().reply(StreamScript())
                waiting = async(dispatcher) { realtime.awaitConnection(5.seconds) }
                // before the client connects, so the wait suspends instead of finishing at once
                held.receive().run()
            }) { _ ->
                val resume = held.receive()
                waiting.cancel()
                resume.run()
                while (!waiting.isCompleted) held.receive().run()

                realtime.awaitConnection(5.seconds).close()
            }
        }
    }
}
