package dev.mokksy.docs.mokksy.streaming

import dev.mokksy.docs.mokksy.sharedMokksy
import dev.mokksy.kotlin.client.SseScript
import dev.mokksy.kotlin.client.StreamScript
import dev.mokksy.kotlin.client.StreamStub
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.ktor.client.HttpClient
import io.ktor.client.request.post
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test

class StreamingKotlinTest {
    private val mokksy = sharedMokksy.scope()
    private val client = HttpClient()

    @AfterEach
    fun afterEach() {
        client.close()
        mokksy.close()
    }

    @Test
    fun `sse`() {
        // [CLIENT-60, SRV-75]
        runBlocking {
// snips-start: streaming_sse
mokksy.sse("/sse").replyScript(
    SseScript()
        .send("One") { delay = 200.milliseconds }
        .send("Two") { delay = 50.milliseconds },
)

val response = client.post("${mokksy.baseUrl()}/sse")

response.status shouldBe HttpStatusCode.OK
response.headers["Content-Type"] shouldContain "text/event-stream"
response.bodyAsText() shouldContain "data: One"
// snips-end: streaming_sse
        }
    }

    @Test
    fun `live`() {
        // [CLIENT-61, CLIENT-63]
        runBlocking {
// snips-start: streaming_live
val events = mokksy.sse("/sse-ll").replyLive()

coroutineScope {
    val pending = async { client.post("${mokksy.baseUrl()}/sse-ll").bodyAsText() }

    // the stream stays open until the test closes it
    val live = events.awaitConnection(5.seconds)
    live.send("heartbeat")
    live.close()

    pending.await() shouldContain "data: heartbeat"
}
// snips-end: streaming_live
        }
    }

    @Test
    fun `raw`() {
        // [SRV-76]
        runBlocking {
// snips-start: streaming_raw
mokksy.stream("/download")
    .framing(StreamStub.Framing.RAW)
    .replyScript(
        StreamScript()
            .send("part-1\n")
            .send("part-2\n") { delay = 50.milliseconds },
    )

client.post("${mokksy.baseUrl()}/download").bodyAsText() shouldBe "part-1\npart-2\n"
// snips-end: streaming_raw
        }
    }
}
