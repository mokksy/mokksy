package dev.mokksy.kotlin.client

import kotlin.time.TimeSource
import io.kotest.matchers.comparables.shouldBeGreaterThanOrEqualTo
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.collections.shouldBeIn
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
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.serialization.json.JsonPrimitive
import kotlin.random.Random
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import org.junit.jupiter.api.Test

internal class WebSocketTest {
    private val path = "/ws-${Random.nextLong().toULong()}"

    private suspend fun withSocket(
        stubs: suspend (MokksyServer) -> Unit,
        block: suspend DefaultClientWebSocketSession.(MokksyServer) -> Unit,
    ) {
        MokksyServer.shared().withScope { mokksy ->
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
                    .onOpen(StreamScript().chunk("hello").chunkBytes("raw".encodeToByteArray()).close(4001, "done"))
                    .replyWebSocket()
        }) {
            next() shouldBe "text:hello"
            next() shouldBe "binary:raw"
            next() shouldBe "close:4001 done"
            stub.verify(1)
        }
    }

    @Test
    suspend fun `delayBetweenChunks spaces the steps`() {
        // [CLIENT-84]
        MokksyServer.shared().withScope { mokksy ->
            mokksy
                .webSocket(path)
                .onOpen(StreamScript().chunk("a").chunk("b"))
                .delayBetweenChunks(200.milliseconds)
                .replyWebSocket()
            val started = TimeSource.Monotonic.markNow()
            HttpClient { install(WebSockets) }.use { http ->
                http.webSocket(mokksy.baseUrl().replaceFirst("http", "ws") + path) {
                    incoming.receive()
                    incoming.receive()
                    started.elapsedNow() shouldBeGreaterThanOrEqualTo 200.milliseconds
                }
            }
        }
    }

    @Test
    suspend fun `replyHeader is sent with a refused handshake`() {
        // [CLIENT-84]
        MokksyServer.shared().withScope { mokksy ->
            mokksy.webSocket(path).replyHeader("WWW-Authenticate", "Bearer").replyError(401, "no", "text/plain")
            HttpClient().use { http ->
                http.get(mokksy.baseUrl() + path).headers["WWW-Authenticate"] shouldBe "Bearer"
            }
        }
    }

    @Test
    suspend fun `replyHeader chooses the subprotocol`() {
        // [CLIENT-84]
        MokksyServer.shared().withScope { mokksy ->
            mokksy.webSocket(path).replyHeader("Sec-WebSocket-Protocol", "realtime").replyWebSocket()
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
            mokksy.webSocket(path).replyWebSocket()
            first =
                mokksy.webSocketMessage(path).bodyContains("ping").once().replyMessages(StreamScript().chunk("first"))
            rest = mokksy.webSocketMessage(path).bodyContains("ping").replyMessages(StreamScript().chunk("again"))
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
        withSocket({ mokksy ->
            mokksy.webSocket(path).replyWebSocket()
            stub = mokksy.webSocketMessage(path).bodyContains("ping").replyMessages(StreamScript().chunk("pong"))
        }) { mokksy ->
            send("pang")
            mokksy.awaitWebSocket(path, 5.seconds).awaitMessage()

            val failure = shouldThrow<AssertionError> { stub.verify(1) }

            failure.message shouldContain "Unmatched requests that came closest"
            failure.message shouldContain "ping"
        }
    }

    @Test
    suspend fun `connection sends and awaits messages in order`() {
        // [CLIENT-85, CLIENT-86]
        withSocket({ it.webSocket(path).replyWebSocket() }) { mokksy ->
            send("""{"n":1}""")
            send(Frame.Binary(true, byteArrayOf(0, -1)))
            val connection = mokksy.awaitWebSocket(path, 5.seconds)

            val text = connection.awaitMessage()
            text.body("/n") shouldBe JsonPrimitive(1)
            text.binary shouldBe false
            val binary = connection.awaitMessage(5.seconds)
            binary.bodyBytes().toList() shouldBe listOf<Byte>(0, -1)
            binary.binary shouldBe true
            // the handshake request and `open` have no frame
            mokksy.events(EventQuery.any()).map { it.binary } shouldBe listOf(null, null, false, true)
            shouldThrow<AssertionError> { connection.awaitMessage(100.milliseconds) }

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
        withSocket({ it.webSocket(path).replyWebSocket() }) { mokksy ->
            HttpClient { install(WebSockets) }.use { http ->
                http.webSocket(mokksy.baseUrl().replaceFirst("http", "ws") + path) {
                    this@withSocket.send("older")
                    send("newer")
                    val first = mokksy.awaitWebSocket(path, 5.seconds)
                    val second = mokksy.awaitWebSocket(path, 5.seconds)

                    first.awaitMessage().body() shouldBe JsonPrimitive("older")
                    second.awaitMessage().body() shouldBe JsonPrimitive("newer")
                    shouldThrow<IllegalStateException> { mokksy.awaitWebSocket(path, 100.milliseconds) }
                }
            }
        }
    }

    @Test
    suspend fun `connection closes without a code`() {
        // [CLIENT-85]
        withSocket({ it.webSocket(path).replyWebSocket() }) { mokksy ->
            mokksy.awaitWebSocket(path, 5.seconds).close()

            // a close frame without a code
            next() shouldBe "close:1005 "
        }
    }

    @Test
    suspend fun `connection aborts without a close frame`() {
        // [CLIENT-85]
        withSocket({ it.webSocket(path).replyWebSocket() }) { mokksy ->
            mokksy.awaitWebSocket(path, 5.seconds).abort()

            incoming.receiveCatching().getOrNull() shouldBe null
            // 1006: dropped without a close frame
            closeReason.await()?.code?.toInt() shouldBeIn listOf(null, 1006)
        }
    }

    @Test
    suspend fun `awaiting a connection ignores HTTP streams and times out`() {
        // [CLIENT-85, CLIENT-62]
        MokksyServer.shared().withScope { mokksy ->
            mokksy.stream(path).replyLive()
            HttpClient().use { http ->
                coroutineScope {
                    val body = async { http.preparePost(mokksy.baseUrl() + path).execute { it.bodyAsText() } }
                    val live = mokksy.awaitLiveStream(path, 5.seconds)

                    val failure = shouldThrow<IllegalStateException> { mokksy.awaitWebSocket(path, 200.milliseconds) }

                    failure.message shouldContain "No WebSocket opened on $path"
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
        MokksyServer.shared().withScope { mokksy ->
            shouldThrow<IllegalStateException> { mokksy.webSocket(path).onOpen(error).replyWebSocket() }
                .message shouldContain "no WebSocket form"
            shouldThrow<IllegalStateException> { mokksy.webSocketMessage(path).replyMessages(error) }
                .message shouldContain "no WebSocket form"
            shouldThrow<UnsupportedOperationException> {
                mokksy.webSocketMessage(path).replyError(500, "x", "text/plain")
            }
        }
    }
}
