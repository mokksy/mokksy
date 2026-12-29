package dev.mokksy.docs.mokksy.websockets

import dev.mokksy.docs.mokksy.sharedMokksy
import dev.mokksy.kotlin.client.StreamScript
import io.kotest.matchers.shouldBe
import io.ktor.client.HttpClient
import io.ktor.client.plugins.websocket.DefaultClientWebSocketSession
import io.ktor.client.plugins.websocket.WebSockets
import io.ktor.client.plugins.websocket.webSocket
import io.ktor.websocket.Frame
import io.ktor.websocket.readText
import io.ktor.websocket.send
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonPrimitive
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test

class WebSocketsKotlinTest {
    private val mokksy = sharedMokksy.scope()
    private val client = HttpClient { install(WebSockets) }

    @AfterEach
    fun afterEach() {
        client.close()
        mokksy.close()
    }

    /** Stands in for the code under test. */
    private suspend fun connect(
        path: String,
        block: suspend DefaultClientWebSocketSession.() -> Unit,
    ) = client.webSocket(mokksy.baseUrl().replaceFirst("http", "ws") + path) { block() }

    private suspend fun DefaultClientWebSocketSession.next(): String =
        withTimeout(5.seconds) { (incoming.receive() as Frame.Text).readText() }

    @Test
    fun `reply`() {
        // [CLIENT-84, CLIENT-87]
        runBlocking {
// snips-start: websockets_reply
mokksy.webSocket("/chat")
    .onOpen(StreamScript().chunk("""{"type":"ready"}"""))
    .replyWebSocket()
val pings = mokksy.webSocketMessage("/chat")
    .matchEquals("/type", "\"ping\"")
    .replyMessages(StreamScript().chunk("""{"type":"pong"}"""))

connect("/chat") { // your code
    next() shouldBe """{"type":"ready"}"""
    send("""{"type":"ping"}""")
    next() shouldBe """{"type":"pong"}"""
}

pings.verify(1)
mokksy.verifyNoUnexpectedMessages()
// snips-end: websockets_reply
        }
    }

    @Test
    fun `drive`() {
        // [CLIENT-85]
        runBlocking {
            mokksy.webSocket("/feed").replyWebSocket()
            connect("/feed") {
                send("""{"type":"subscribe","topic":"prices"}""")

// snips-start: websockets_drive
val connection = mokksy.awaitWebSocket("/feed", 5.seconds)
val subscribe = connection.awaitMessage()
subscribe.body("/topic") shouldBe JsonPrimitive("prices")

connection.send("""{"price":42}""")
next() shouldBe """{"price":42}""" // your code received it

connection.close(1001, "going away")
// snips-end: websockets_drive
            }
        }
    }
}
