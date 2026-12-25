package dev.mokksy.docs.mokksy.failuresimulation

import dev.mokksy.kotlin.client.HttpStub
import dev.mokksy.kotlin.client.respondsError
import dev.mokksy.docs.mokksy.sharedMokksy
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.request.post
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import java.io.IOException
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test

class FailureSimulationKotlinTest {
    private val mokksy = sharedMokksy.scope()
    private val client = HttpClient()

    @AfterEach
    fun afterEach() {
        client.close()
        mokksy.close()
    }

    @Test
    fun `delay`() {
        // [CLIENT-21, SRV-70]
        runBlocking {
// snips-start: failure_simulation_delay
mokksy.stub(HttpStub.Method.GET, "/slow")
    .delay(2.seconds)
    .reply("eventually-ok")

shouldThrow<TimeoutCancellationException> {
    withTimeout(200.milliseconds) { client.get("${mokksy.baseUrl()}/slow") }
}
// snips-end: failure_simulation_delay
        }
    }

    @Test
    fun `chunks`() {
        // [SRV-75]
        runBlocking {
// snips-start: failure_simulation_chunks
mokksy.register("""{"method":"GET","path":"/slow-stream","respond":{"kind":"stream","framing":"raw","steps":[{"action":"chunk","data":"first\n"},{"action":"chunk","data":"second\n","delayMs":500}]}}""")

client.get("${mokksy.baseUrl()}/slow-stream").bodyAsText() shouldBe "first\nsecond\n"
// snips-end: failure_simulation_chunks
        }
    }

    @Test
    fun `hang`() {
        // [SRV-76]
        runBlocking {
// snips-start: failure_simulation_hang
mokksy.register("""{"method":"GET","path":"/never-finishes","respond":{"kind":"live","framing":"sse"}}""")

shouldThrow<TimeoutCancellationException> {
    withTimeout(500.milliseconds) { client.get("${mokksy.baseUrl()}/never-finishes").bodyAsText() }
}
// snips-end: failure_simulation_hang
        }
    }

    @Test
    fun `rate_limit`() {
        // [SRV-72, SRV-73]
        runBlocking {
// snips-start: failure_simulation_rate_limit
mokksy.stub(HttpStub.Method.POST, "/payments").reply(
    """{"error":"rate_limited"}""",
    status = HttpStub.BodyStatus(429),
    contentType = "application/json",
    headers = mapOf("Retry-After" to "30"),
)

val response = client.post("${mokksy.baseUrl()}/payments")

response.status shouldBe HttpStatusCode.TooManyRequests
response.headers["Retry-After"] shouldBe "30"
// snips-end: failure_simulation_rate_limit
        }
    }

    @Test
    fun `malformed`() {
        // [SRV-76]
        runBlocking {
// snips-start: failure_simulation_malformed
mokksy.register("""{"method":"GET","path":"/malformed-sse","respond":{"kind":"stream","framing":"raw","headers":{"Content-Type":"text/event-stream"},"steps":[{"action":"chunk","data":"data: {invalid json}\n\n"}]}}""")

client.get("${mokksy.baseUrl()}/malformed-sse").bodyAsText() shouldBe "data: {invalid json}\n\n"
// snips-end: failure_simulation_malformed
        }
    }

    @Test
    fun `partial`() {
        // [SRV-75]
        runBlocking {
// snips-start: failure_simulation_partial
mokksy.register("""{"method":"GET","path":"/partial-stream","respond":{"kind":"stream","framing":"raw","steps":[{"action":"chunk","data":"first\n"},{"action":"abort","delayMs":50}]}}""")

shouldThrow<IOException> { client.get("${mokksy.baseUrl()}/partial-stream").bodyAsText() }
// snips-end: failure_simulation_partial
        }
    }

    @Test
    fun `wrong data`() {
        // [SRV-145, CLIENT-23]
        runBlocking {
// snips-start: kotlin_failure_simulation_wrong_data
mokksy.openai().chat().model("gpt-6-luna") respondsError {
    status = 200
    body = """
    {"id": "c", "object": "chat.completion", "created": 0, "model": "gpt-6-luna",
     "choices": [{"index": 0, "finish_reason": "tool_calls", "message": {"role": "assistant", "content": null,
       "tool_calls": [{"id": "call-1", "type": "function",
         "function": {"name": "get_weather", "arguments": "{\"city\":"}}]}}]}
    """
}
// snips-end: kotlin_failure_simulation_wrong_data
        }
    }
}
