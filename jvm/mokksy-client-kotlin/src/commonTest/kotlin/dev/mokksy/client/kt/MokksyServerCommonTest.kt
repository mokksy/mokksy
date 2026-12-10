package dev.mokksy.client.kt

import io.kotest.assertions.throwables.shouldThrow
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

/** The shared server: started by the tests on the JVM, found through `MOKKSY_URL` elsewhere. */
internal expect suspend fun testServer(): MokksyServer

/** Runs on every target; `runTest` is what multiplatform users write, so its virtual clock must be harmless. */
internal class MokksyServerCommonTest {
    @Test
    fun `should register a stub and serve it`() =
        runTest {
            val mokksy = testServer()
            val model = "gpt-${Random.nextInt(100000)}"
            mokksy.openai().chat().model(model).userMessageContains("common") responds { text = "Hello, KMP" }

            HttpClient().use { http ->
                http
                    .post("${mokksy.baseUrl()}/v1/chat/completions") {
                        setBody("""{"model":"$model","messages":[{"role":"user","content":"common"}]}""")
                    }.bodyAsText() shouldContain "Hello, KMP"
            }
        }

    @Test
    fun `should feed a live stream`() =
        runTest {
            val mokksy = testServer()
            val path = "/live-${Random.nextInt(100000)}"
            mokksy.stream(path).replyLive()

            HttpClient().use { http ->
                val body = async { http.post(mokksy.baseUrl() + path).bodyAsText() }
                mokksy.awaitLiveStream(path, 5.seconds).chunk("first").close()

                body.await() shouldContain "data: first"
            }
        }

    @Test
    fun `should give up waiting for a live stream that never opens`() =
        runTest {
            val path = "/never-${Random.nextInt(100000)}"

            val e = shouldThrow<IllegalStateException> { testServer().awaitLiveStream(path, 1.seconds) }

            e.message shouldBe "No live stream opened on $path within 1s"
        }

    @Test
    fun `should fail to connect when nothing listens`() =
        runTest {
            val e = shouldThrow<IllegalStateException> { MokksyServer.connect("http://127.0.0.1:9/") }

            e.message shouldBe "Cannot reach mokksy at http://127.0.0.1:9/"
        }
}
