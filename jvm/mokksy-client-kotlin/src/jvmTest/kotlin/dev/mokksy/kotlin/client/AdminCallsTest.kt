package dev.mokksy.kotlin.client

import com.sun.net.httpserver.HttpServer
import dev.mokksy.kotlin.client.a2a.A2aMock
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldNotBeEmpty
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.string.shouldContain
import io.ktor.client.HttpClient
import io.ktor.client.request.post
import io.ktor.client.statement.bodyAsText
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout
import java.net.InetSocketAddress
import kotlin.random.Random
import org.junit.jupiter.api.Test
import kotlin.time.Duration.Companion.seconds

internal class AdminCallsTest {
    /** Looks healthy and holds one live stream, but refuses every other admin call. */
    private suspend fun withRefusingServer(block: suspend (MokksyClient) -> Unit) {
        val http = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        http.createContext("/") { exchange ->
            val path = exchange.requestURI.path
            val status = if (path == "/__mokksy/health" || path == "/__mokksy/streams") 200 else 500
            val body = (if (path == "/__mokksy/streams") """[{"id":"s1"}]""" else "refused").toByteArray()
            exchange.sendResponseHeaders(status, body.size.toLong())
            exchange.responseBody.write(body)
            exchange.close()
        }
        http.start()
        try {
            Mokksy.connect("http://127.0.0.1:${http.address.port}").use { block(it) }
        } finally {
            http.stop(0)
        }
    }

    @Test
    suspend fun `reset removes stubs and requests`() {
        // [CLIENT-42, CLIENT-35]
        // own server: reset covers every client of it
        Mokksy.start().use { server ->
            server.register("""{"path":"/ping","reply":{"kind":"raw","body":"hi"}}""")
            HttpClient().use { http ->
                http.post("${server.baseUrl()}/ping").bodyAsText() shouldBe "hi"
                server.requests().shouldNotBeEmpty()

                server.reset()

                server.requests().shouldBeEmpty()
                http.post("${server.baseUrl()}/ping").status.value shouldBe 404
            }
        }
    }

    @Test
    suspend fun `reset fails when the server refuses`() {
        // [CLIENT-42]
        withRefusingServer { server ->
            shouldThrow<IllegalStateException> { server.reset() }.message shouldContain "500"
        }
    }

    @Suppress("StringShouldBeRawString") // SSE frames end in blank lines, clearer escaped
    @Test
    suspend fun `live stream sends error frames`(): Unit = mokksy.withScope { scope ->
        // [CLIENT-63]
        val path = "/live-error-${Random.nextInt(100000)}"
        val stub = scope.sse(path).replyLive()
        HttpClient().use { http ->
            coroutineScope {
                val body = async { http.post(scope.baseUrl() + path).bodyAsText() }

                stub.awaitConnection(5.seconds).send("a").error("boom").close()

                withTimeout(5.seconds) { body.await() } shouldBe "data: a\n\nevent: error\ndata: boom\n\n"
            }
        }
    }

    @Test
    suspend fun `live stream abort breaks the connection`(): Unit = mokksy.withScope { scope ->
        // [CLIENT-63]
        val path = "/live-abort-${Random.nextInt(100000)}"
        val stub = scope.sse(path).replyLive()
        HttpClient().use { http ->
            coroutineScope {
                val body = async { runCatching { http.post(scope.baseUrl() + path).bodyAsText() } }

                stub.awaitConnection(5.seconds).abort()

                withTimeout(5.seconds) { body.await() }.isFailure shouldBe true
            }
        }
    }

    @Test
    suspend fun `close releases the HTTP client`() {
        // [KT-13]
        val client = Mokksy.connect(mokksy.baseUrl())

        client.close()

        // the client shuts down asynchronously
        val failure =
            withTimeout(5.seconds) {
                var error: Throwable? = null
                while (error == null) {
                    error = runCatching { client.requests() }.exceptionOrNull()
                    if (error == null) delay(20)
                }
                error
            }
        failure shouldNotBe null
    }

    @Test
    suspend fun `live stream commands fail when the server rejects them`() {
        // [CLIENT-63]
        withRefusingServer { server ->
            // the server refuses every call, so the handle is built directly
            val live = LiveStream(server, "s1")

            shouldThrow<IllegalStateException> { live.send("x") }
            shouldThrow<IllegalStateException> { live.error("x") }
            shouldThrow<IllegalStateException> { live.close() }
            shouldThrow<IllegalStateException> { live.abort() }
        }
    }

    @Test
    suspend fun `unexpected requests checks fail when the server dropped unmatched entries`() {
        // [CLIENT-73, CLIENT-34, KT-42]
        val http = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        http.createContext("/") { exchange ->
            val adding = exchange.requestMethod == "POST"
            val body = (if (adding) """{"id":"s"}""" else "[]").toByteArray()
            exchange.responseHeaders.add("x-mokksy-count", "0")
            exchange.responseHeaders.add("Mokksy-Journal-Dropped-Unmatched", "3")
            exchange.sendResponseHeaders(if (adding) 201 else 200, body.size.toLong())
            exchange.responseBody.write(body)
            exchange.close()
        }
        http.start()
        try {
            Mokksy.connect("http://127.0.0.1:${http.address.port}").use { client ->
                shouldThrow<AssertionError> { client.verifyNoUnexpectedRequests() }
                    .message shouldContain "3 unmatched requests were dropped"
                shouldThrow<AssertionError> { A2aMock(client).verifyNoUnexpectedRequests() }
                    .message shouldContain "3 unmatched requests were dropped"
                val stub = client.register("""{"path":"/p","reply":{"kind":"raw"}}""")
                shouldThrow<AssertionError> { stub.verify(1) }
                    .message shouldContain "3 unmatched requests were dropped"
            }
        } finally {
            http.stop(0)
        }
    }
}
