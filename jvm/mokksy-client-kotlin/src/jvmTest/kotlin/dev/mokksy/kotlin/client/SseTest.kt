@file:Suppress("StringShouldBeRawString") // wire bytes, with their line breaks

package dev.mokksy.kotlin.client

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.string.shouldContain
import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.statement.bodyAsText
import io.ktor.http.contentType
import kotlin.random.Random
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.jupiter.api.Test

class SseTest {
    private val path = "/sse-${Random.nextLong()}"

    private suspend fun withScope(block: suspend (MokksyScope, HttpClient) -> Unit) {
        Mokksy.shared().withScope { mokksy -> HttpClient().use { block(mokksy, it) } }
    }

    @Test
    suspend fun `a script writes events, comments and raw bytes, also to GET`(): Unit =
        withScope { mokksy, http ->
            // [CLIENT-60, CLIENT-125]
            mokksy.sse(path) replyScript
                SseScript()
                    .comment("hi")
                    .send("one") {
                        event = "delta"
                        id = "1"
                        retry = 1.seconds
                    }.sendRaw("data: cut")
                    .error("boom")

            val response = http.get(mokksy.baseUrl() + path)

            response.contentType().toString() shouldBe "text/event-stream"
            response.bodyAsText() shouldBe
                ": hi\nevent: delta\nid: 1\nretry: 1000\ndata: one\n\ndata: cutevent: error\ndata: boom\n\n"
        }

    @Test
    suspend fun `an SSE connection is a live stream and keeps its type in a chain`(): Unit =
        withScope { mokksy, http ->
            // [CLIENT-63, CLIENT-126]
            val stub: LiveStub<LiveStream> = mokksy.sse(path).replyLive()
            val typed = mokksy.sse("$path-typed").replyLive()
            coroutineScope {
                val body = async { http.post(mokksy.baseUrl() + path).bodyAsText() }
                val other = async { http.post(mokksy.baseUrl() + "$path-typed").bodyAsText() }

                stub.awaitConnection(5.seconds).send("a").close()
                val live = typed.awaitConnection(5.seconds)
                live
                    .send("b")
                    .comment("still here")
                    .error("boom") { id = "2" }
                    .sendRaw("x")
                    .close()

                body.await() shouldBe "data: a\n\n"
                other.await() shouldBe "data: b\n\n: still here\nevent: error\nid: 2\ndata: boom\n\nx"
            }
        }

    @Test
    suspend fun `a JsonObject is sent as data, not as a command`(): Unit =
        withScope { mokksy, http ->
            // [CLIENT-63]
            val stub = mokksy.sse(path).replyLive()
            coroutineScope {
                val body = async { http.post(mokksy.baseUrl() + path).bodyAsText() }

                stub.awaitConnection(5.seconds).send(buildJsonObject { put("action", "abort") }).close()

                body.await() shouldBe "data: {\"action\":\"abort\"}\n\n"
            }
        }

    @Test
    suspend fun `each stub finds its own connections one by one`(): Unit =
        withScope { mokksy, http ->
            // [CLIENT-126]
            val first = mokksy.sse(path) { header("x-n", "1") }.replyLive()
            val second = mokksy.sse(path) { header("x-n", "2") }.replyLive()
            coroutineScope {
                fun open(n: String) = async { http.get(mokksy.baseUrl() + path) { header("x-n", n) }.bodyAsText() }
                val two = open("2")
                val one = open("1")
                val again = open("1")

                val a = first.awaitConnection(5.seconds)
                val b = first.awaitConnection(5.seconds)
                a.id shouldNotBe b.id
                a.send("a").close()
                b.send("b").close()
                second.awaitConnection(5.seconds).send("c").close()

                two.await() shouldBe "data: c\n\n"
                listOf(one.await(), again.await()) shouldContainExactlyInAnyOrder listOf("data: a\n\n", "data: b\n\n")
                shouldThrow<IllegalStateException> { first.awaitConnection(100.milliseconds) }
                    .message shouldContain "No connection of stub ${first.id}"
            }
        }
}
