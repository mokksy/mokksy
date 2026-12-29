package dev.mokksy.kotlin.client

import com.sun.net.httpserver.HttpServer
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.comparables.shouldBeLessThan
import io.kotest.matchers.longs.shouldBeLessThan
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.ktor.client.HttpClient
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonPrimitive
import java.net.InetSocketAddress
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicInteger
import kotlin.random.Random
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource
import org.junit.jupiter.api.Test

internal class EventsTest {
    private val pay = "/pay-${Random.nextLong().toULong()}"
    private val ship = "/ship-${Random.nextLong().toULong()}"

    private suspend fun withMokksy(block: suspend (MokksyServer, suspend (String, String) -> Unit) -> Unit) {
        MokksyServer.shared().withScope { server ->
            HttpClient().use { http ->
                block(server) { path, body -> http.post(server.baseUrl() + path) { setBody(body) } }
            }
        }
    }

    @Test
    suspend fun `events are filtered by path, stub, matchers and position`() {
        // [CLIENT-80]
        withMokksy { mokksy, post ->
            val stub = mokksy.register("""{"path":"$pay","respond":{"kind":"raw"}}""")
            post(pay, """{"amount":10,"note":"first order"}""")
            post(pay, """{"amount":20}""")
            post(ship, "{}")

            val all = mokksy.events(EventQuery.any()).filterIsInstance<RequestEvent>()
            all.map { it.request.path } shouldContainExactly listOf(pay, pay, ship)
            all[0].seq shouldBeLessThan all[1].seq
            mokksy.events(EventQuery.request(pay).matchEquals("/amount", "20")).map { it.seq } shouldContainExactly
                listOf(all[1].seq)
            mokksy.events(EventQuery.any().matchContains("/note", "first")).map { it.seq } shouldContainExactly
                listOf(all[0].seq)
            mokksy.events(EventQuery.any().matchNear("/amount", 10.0)).map { it.seq } shouldContainExactly
                listOf(all[0].seq)
            mokksy.events(EventQuery.any().stub(stub)).map { it.type } shouldContainExactly
                listOf("request", "response", "request", "response")
            val after = mokksy.events(EventQuery.any().after(all[1])).map { it.seq }
            after shouldContain all[2].seq
            after.forEach { all[1].seq shouldBeLessThan it }
        }
    }

    @Test
    suspend fun `awaitEvent returns a later arrival and lists what came on timeout`() {
        // [CLIENT-80]
        withMokksy { mokksy, post ->
            coroutineScope {
                launch {
                    delay(100.milliseconds)
                    post(pay, "{}")
                }
                mokksy.awaitEvent(EventQuery.request(pay), 5.seconds).request.path shouldBe pay
            }

            val failure = shouldThrow<AssertionError> { mokksy.awaitEvent(EventQuery.request(ship), 100.milliseconds) }
            failure.message shouldContain "No event request $ship"
            failure.message shouldContain "POST $pay"
        }
    }

    @Test
    suspend fun `counts, absence and order are verified`() {
        // [CLIENT-81]
        withMokksy { mokksy, post ->
            post(pay, "{}")
            post(ship, "{}")

            mokksy.verifyEvents(EventQuery.request(pay), 1)
            mokksy.verifyNoEvents(EventQuery.request("/never"), 100.milliseconds)
            mokksy.verifyOrder(EventQuery.request(pay), EventQuery.request(ship))
            shouldThrow<AssertionError> { mokksy.verifyEvents(EventQuery.request(pay), 2) }
                .message shouldContain "expected 2, found 1"
            shouldThrow<AssertionError> { mokksy.verifyNoEvents(EventQuery.request(pay), 100.milliseconds) }
                .message shouldContain "POST $pay"
            shouldThrow<AssertionError> {
                mokksy.verifyOrder(EventQuery.request(ship), EventQuery.request(pay))
            }.message shouldContain "request $pay"
        }
    }

    /** A server whose event queries report a drop and find the event on the third, after [stallMillis] each. */
    @Test
    suspend fun `typed queries return the events of an exchange`() {
        // [CLIENT-88, CLIENT-89, CLIENT-90, CLIENT-92]
        withMokksy { mokksy, post ->
            mokksy
                .stub(HttpStub.Method.POST, pay)
                .recordResponse(true)
                .reply("""{"ok":true}""", HttpStub.BodyStatus(202), "application/json")
            post(pay, """{"amount":10}""")

            val request = mokksy.awaitEvent(EventQuery.request(pay))
            val response = mokksy.awaitEvent(EventQuery.response().exchange(request).status(202))

            response.status shouldBe 202
            response.body("/ok") shouldBe JsonPrimitive(true)
            response.exchange shouldBe request.seq
            response.request shouldBe null
            mokksy.events(EventQuery.any().exchange(request)).map { it::class } shouldContainExactly
                listOf(RequestEvent::class, ResponseEvent::class)
        }
    }

    @Test
    suspend fun `a webhook reply keeps the webhook as its request`() {
        // [CLIENT-88, CLIENT-89]
        withMokksy { mokksy, post ->
            val hook = mokksy.baseUrl() + ship
            mokksy.register(
                """{"path":"$pay","respond":{"kind":"raw"},"then":[{"action":"webhook","url":"$hook"}]}""",
            )
            post(pay, "{}")

            val reply = mokksy.awaitEvent(EventQuery.webhookReply())

            reply.request.path shouldBe reply.path
            reply.path shouldContain ship
        }
    }

    @Test
    suspend fun `a streamed reply has chunks and an end`() {
        // [CLIENT-89, CLIENT-90, CLIENT-92]
        withMokksy { mokksy, post ->
            mokksy.stream(pay).recordResponse(true).replyScript(StreamScript().chunk("a").abort(10.milliseconds))

            coroutineScope {
                launch { runCatching { post(pay, "{}") } }
                val close = mokksy.awaitEvent(EventQuery.connectionClosed().path(pay))
                val chunk = mokksy.awaitEvent(EventQuery.streamChunk().stream(close.stream!!))

                close.aborted shouldBe true
                close.handshake shouldBe null
                chunk.body() shouldBe JsonPrimitive("a")
                chunk.handshake shouldBe null
            }
        }
    }

    @Test
    suspend fun `awaitOrder waits for each query in turn`() {
        // [CLIENT-91]
        withMokksy { mokksy, post ->
            mokksy.stub(HttpStub.Method.POST, pay).reply(204)

            coroutineScope {
                launch {
                    delay(100.milliseconds)
                    post(pay, "{}")
                    post(ship, "{}")
                }
                val events =
                    mokksy.awaitOrder(
                        EventQuery.request(pay),
                        EventQuery.response().path(pay),
                        EventQuery.request(ship),
                    )
                events.map { it.type to it.path } shouldContainExactly
                    listOf("request" to pay, "response" to pay, "request" to ship)
            }

            val failure =
                shouldThrow<AssertionError> {
                    mokksy.awaitOrder(EventQuery.request(ship), EventQuery.request(pay), timeout = 100.milliseconds)
                }
            failure.message shouldContain "No event request $pay after #"
        }
    }

    @Test
    suspend fun `the queries of an order share one timeout`() {
        // [CLIENT-91]
        val slow = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        slow.createContext("/") { exchange ->
            var body = "[]"
            if (exchange.requestURI.path == "/__mokksy/events/query") {
                Thread.sleep(700)
                body = """[{"seq":9,"exchange":9,"type":"request","method":"POST","path":"/p","headers":{},""" +
                    """"timestampMs":1,"body":null}]"""
                exchange.responseHeaders.add("Mokksy-Journal-Last-Seq", "9")
            }
            val bytes = body.toByteArray()
            exchange.sendResponseHeaders(200, bytes.size.toLong())
            exchange.responseBody.write(bytes)
            exchange.close()
        }
        slow.start()
        try {
            MokksyServer.connect("http://127.0.0.1:${slow.address.port}").use { client ->
                shouldThrow<AssertionError> {
                    client.awaitOrder(EventQuery.any(), EventQuery.any(), timeout = 100.milliseconds)
                }
            }
        } finally {
            slow.stop(0)
        }
    }

    @Test
    suspend fun `an order not found after a drop is unknown`() {
        // [CLIENT-91]
        withEventsServer(stalls = false) { client ->
            val late = EventQuery.request("/late")
            val failure = shouldThrow<AssertionError> { client.awaitOrder(late, late, timeout = 500.milliseconds) }
            failure.message shouldContain "No event request /late after #9"
            failure.message shouldContain "#4 were dropped"
            failure.message shouldContain "result is unknown"
        }
    }

    private suspend fun withEventsServer(
        stalls: Boolean,
        block: suspend (MokksyServer) -> Unit,
    ) {
        val queries = AtomicInteger()
        val release = CountDownLatch(1)
        val http = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        http.createContext("/") { exchange ->
            var body = "[]"
            var status = 200
            val path = exchange.requestURI.path
            if (path == "/__mokksy/stubs") {
                status = 201
                body = """{"id":"s"}"""
            }
            exchange.responseHeaders.add("x-mokksy-count", "0")
            if (path == "/__mokksy/events/query") {
                if (queries.incrementAndGet() == 3) {
                    body = """[{"seq":9,"exchange":9,"type":"request","method":"POST","path":"/late","headers":{},""" +
                        """"timestampMs":1,"body":null}]"""
                }
                exchange.responseHeaders.add("Mokksy-Journal-Last-Seq", "8")
                exchange.responseHeaders.add("Mokksy-Journal-Dropped-Through", "4")
            }
            val bytes = body.toByteArray()
            exchange.sendResponseHeaders(status, bytes.size.toLong())
            if (stalls && (path == "/__mokksy/events/query" || path == "/__mokksy/unmatched")) {
                // headers arrive, the body does not
                exchange.responseBody.flush()
                release.await()
            }
            exchange.responseBody.write(bytes)
            exchange.close()
        }
        http.start()
        try {
            MokksyServer.connect("http://127.0.0.1:${http.address.port}").use { block(it) }
        } finally {
            release.countDown()
            http.stop(0)
        }
    }

    @Test
    suspend fun `dropped events fail counts but not waiting`() {
        // [CLIENT-80, CLIENT-81]
        withEventsServer(stalls = false) { mokksy ->
            mokksy.awaitEvent(EventQuery.any(), 5.seconds).seq shouldBe 9
            shouldThrow<AssertionError> { mokksy.verifyNoEvents(EventQuery.any(), 100.milliseconds) }
                .message shouldContain "#4 were dropped"
            shouldThrow<AssertionError> { mokksy.verifyEvents(EventQuery.any(), 0) }
                .message shouldContain "#4 were dropped"
        }
    }

    @Test
    suspend fun `a stalled server fails a wait instead of hanging it`() {
        // [CLIENT-80, CLIENT-81]
        withEventsServer(stalls = true) { mokksy ->
            val started = TimeSource.Monotonic.markNow()
            shouldThrow<AssertionError> { mokksy.awaitEvent(EventQuery.any(), 100.milliseconds) }
            shouldThrow<AssertionError> { mokksy.verifyNoEvents(EventQuery.any(), 100.milliseconds) }
            started.elapsedNow() shouldBeLessThan 5.seconds
        }
    }

    @Test
    suspend fun `a slow server cannot stretch a wait past a second after its timeout`() {
        // [CLIENT-80, CLIENT-81]
        val slow = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        slow.createContext("/") { exchange ->
            if (exchange.requestURI.path == "/__mokksy/events/query") {
                Thread.sleep(600)
                exchange.responseHeaders.add("Mokksy-Journal-Last-Seq", "0")
            }
            val bytes = "[]".toByteArray()
            exchange.sendResponseHeaders(200, bytes.size.toLong())
            exchange.responseBody.write(bytes)
            exchange.close()
        }
        slow.start()
        try {
            MokksyServer.connect("http://127.0.0.1:${slow.address.port}").use { mokksy ->
                var started = TimeSource.Monotonic.markNow()
                shouldThrow<AssertionError> { mokksy.awaitEvent(EventQuery.any(), 100.milliseconds) }
                started.elapsedNow() shouldBeLessThan 1500.milliseconds
                started = TimeSource.Monotonic.markNow()
                shouldThrow<AssertionError> { mokksy.verifyNoEvents(EventQuery.any(), 100.milliseconds) }
                started.elapsedNow() shouldBeLessThan 1500.milliseconds
            }
        } finally {
            slow.stop(0)
        }
    }

    @Test
    suspend fun `a failed lookup for the message does not replace the assertion`() {
        // [CLIENT-80, CLIENT-82]
        val queries = AtomicInteger()
        val failing = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        failing.createContext("/") { exchange ->
            val status =
                when (exchange.requestURI.path) {
                    "/__mokksy/stubs" -> 201
                    "/__mokksy/unmatched" -> 500
                    "/__mokksy/events/query" -> if (queries.incrementAndGet() == 1) 200 else 500
                    else -> 200
                }
            val bytes = (if (status == 201) """{"id":"s"}""" else "[]").toByteArray()
            exchange.responseHeaders.add("x-mokksy-count", "0")
            exchange.responseHeaders.add("Mokksy-Journal-Last-Seq", "0")
            exchange.sendResponseHeaders(status, bytes.size.toLong())
            exchange.responseBody.write(bytes)
            exchange.close()
        }
        failing.start()
        try {
            MokksyServer.connect("http://127.0.0.1:${failing.address.port}").use { mokksy ->
                val noEvent = shouldThrow<AssertionError> { mokksy.awaitEvent(EventQuery.any(), 0.seconds) }
                noEvent.message shouldContain "No event any event"
                noEvent.message shouldContain "could not be listed"
                val stub = mokksy.register("{}")
                shouldThrow<AssertionError> { stub.awaitRequests(1, 0.seconds) }
                    .message shouldContain "expected 1; the unmatched requests could not be listed"
            }
        } finally {
            failing.stop(0)
        }
    }

    @Test
    suspend fun `a stalled near miss lookup still reports the count`() {
        // [CLIENT-82]
        withEventsServer(stalls = true) { mokksy ->
            val stub = mokksy.register("{}")
            val failure = shouldThrow<AssertionError> { stub.awaitRequests(1, 100.milliseconds) }
            failure.message shouldContain "expected 1"
            failure.message shouldContain "could not be listed"
        }
    }

    @Test
    suspend fun `negative durations are rejected`() {
        // [CLIENT-80, CLIENT-81]
        withMokksy { mokksy, _ ->
            val negative = (-1).milliseconds
            shouldThrow<IllegalArgumentException> { mokksy.awaitEvent(EventQuery.any(), negative) }
            shouldThrow<IllegalArgumentException> { mokksy.verifyNoEvents(EventQuery.any(), negative) }
        }
    }

    @Test
    suspend fun `awaitRequests waits for the stub to serve`() {
        // [CLIENT-82]
        withMokksy { mokksy, post ->
            val stub = mokksy.register("""{"path":"$pay","respond":{"kind":"raw"}}""")
            coroutineScope {
                launch {
                    delay(100.milliseconds)
                    post(pay, "{}")
                }
                stub.awaitRequests(1, 5.seconds)
            }

            shouldThrow<AssertionError> { stub.awaitRequests(2, 100.milliseconds) }
                .message shouldContain "served 1 request(s), expected 2"
        }
    }

    @Test
    suspend fun `awaitEvents collects them as they arrive`() {
        // [CLIENT-80]
        withMokksy { mokksy, post ->
            post(pay, """{"n":1}""")
            coroutineScope {
                launch {
                    delay(100.milliseconds)
                    post(pay, """{"n":2}""")
                }
                val events = mokksy.awaitEvents(EventQuery.request(pay), 2)
                events.map { it.request.body("/n").toString() } shouldContainExactly listOf("1", "2")
            }

            val failure =
                shouldThrow<AssertionError> { mokksy.awaitEvents(EventQuery.request(pay), 3, 100.milliseconds) }
            failure.message shouldContain "Found 2 of 3 events request $pay"
            shouldThrow<IllegalArgumentException> { mokksy.awaitEvents(EventQuery.request(pay), 0) }
        }
    }

    @Test
    suspend fun `where filters what the matchers cannot`() {
        // [CLIENT-80, CLIENT-81]
        withMokksy { mokksy, post ->
            post(pay, """{"n":1}""")
            post(pay, """{"n":2}""")
            val second = EventQuery.request(pay).where { it.request.body("/n").toString() == "2" }

            mokksy.awaitEvent(second).request.body("/n").toString() shouldBe "2"
            mokksy.verifyEvents(second, 1)
            mokksy.verifyNoEvents(EventQuery.request(pay).where { false }, 100.milliseconds)
            mokksy.verifyOrder(EventQuery.request(pay), second)
            shouldThrow<AssertionError> { mokksy.verifyOrder(second, EventQuery.request(pay)) }
        }
    }
}
