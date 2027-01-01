package dev.mokksy.kotlin.client

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.comparables.shouldBeGreaterThanOrEqualTo
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.ktor.client.HttpClient
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import kotlin.random.Random
import kotlin.test.Test
import kotlin.time.Duration.Companion.seconds
import kotlin.time.measureTimedValue

/** The shared server selected by the platform test fixture. */
internal expect suspend fun testServer(): Mokksy

/** Runs on every target; `runTest` is what multiplatform users write, so its virtual clock must be harmless. */
internal class MokksyCommonTest {
    @Test
    fun `should register a stub and serve it`() =
        runTest {
            // [KT-30, SRV-80]
            testServer().withScope { mokksy ->
                val modelId = "gpt-${Random.nextInt(100000)}"
                mokksy.openai.chat { model = modelId; userMessageContains("common") } replyText "Hello, KMP"

                HttpClient().use { http ->
                    http
                        .post("${mokksy.baseUrl()}/v1/chat/completions") {
                            setBody("""{"model":"$modelId","messages":[{"role":"user","content":"common"}]}""")
                        }.bodyAsText() shouldContain "Hello, KMP"
                }
            }
        }

    @Test
    fun `should feed a live stream`() =
        runTest {
            // [CLIENT-61]
            testServer().withScope { mokksy ->
                val path = "/live-${Random.nextInt(100000)}"
                val stub = mokksy.sse(path).replyLive()

                HttpClient().use { http ->
                    val body = async { http.post(mokksy.baseUrl() + path).bodyAsText() }
                    stub.awaitConnection(5.seconds).send("first").close()

                    body.await() shouldContain "data: first"
                }
            }
        }

    @Test
    fun `should give up waiting for a live stream that never opens`() =
        runTest {
            // [KT-82, CLIENT-62]
            val path = "/never-${Random.nextInt(100000)}"

            val server = testServer()
            val stub = server.stream(path).replyLive()
            val (e, elapsed) =
                measureTimedValue { shouldThrow<IllegalStateException> { stub.awaitConnection(1.seconds) } }

            elapsed shouldBeGreaterThanOrEqualTo 1.seconds
            e.message shouldBe "No connection of stub ${stub.id} opened within 1s"
        }

    @Test
    fun `should fail to connect when nothing listens`() =
        runTest {
            // [CLIENT-10]
            val e = shouldThrow<IllegalStateException> { Mokksy.connect("http://127.0.0.1:9/") }

            e.message shouldBe "Cannot reach mokksy at http://127.0.0.1:9/"
        }

    @Test
    fun `should name the line that created an unfinished stub`() =
        runTest {
            // [CLIENT-110]
            val e = shouldThrow<IllegalStateException> { testServer().withScope { it.get("/unfinished") } }

            e.message!!.lines()[1] shouldContain "MokksyCommonTest.kt:"
        }
}
