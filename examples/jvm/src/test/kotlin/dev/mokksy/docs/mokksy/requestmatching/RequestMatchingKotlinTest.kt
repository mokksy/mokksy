package dev.mokksy.docs.mokksy.requestmatching

import dev.mokksy.docs.mokksy.sharedMokksy
import io.kotest.matchers.shouldBe
import io.ktor.client.HttpClient
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test

class RequestMatchingKotlinTest {
    private val mokksy = sharedMokksy.scope()
    private val client = HttpClient()

    @AfterEach
    fun afterEach() {
        client.close()
        mokksy.close()
    }

    @Test
    fun `specificity`() {
        // [SRV-46, SRV-60]
        runBlocking {
// snips-start: request_matching_specificity
// Generic: matches any POST to /users
mokksy.post("/users").replyText("any user")

// Specific: matches only requests whose body contains "admin"
mokksy.post("/users") { bodyContains("admin") } replyText "admin user"

client.post("${mokksy.baseUrl()}/users") { setBody("admin") }.bodyAsText() shouldBe "admin user"
client.post("${mokksy.baseUrl()}/users") { setBody("regular") }.bodyAsText() shouldBe "any user"
// snips-end: request_matching_specificity
        }
    }

    @Test
    fun `priority`() {
        // [SRV-60]
        runBlocking {
// snips-start: request_matching_priority
// Fallback: any "gpt" model, with a lower priority
mokksy.register(
    """{"method":"POST","path":"/v1/chat/completions","priority":-1,
        "match":[{"path":"/model","contains":"gpt"}],
        "reply":{"kind":"raw","status":400,"body":{"error":"unsupported model"}}}""",
)

// Specific: the default priority is 0
mokksy.post("/v1/chat/completions") { body("/model", "gpt-6.2-sol") } replyText "gpt-6.2-sol reply"

client.post("${mokksy.baseUrl()}/v1/chat/completions") { setBody("""{"model":"gpt-6.2-sol"}""") }.status shouldBe HttpStatusCode.OK
client.post("${mokksy.baseUrl()}/v1/chat/completions") { setBody("""{"model":"gpt-6-luna"}""") }.status shouldBe HttpStatusCode.BadRequest
// snips-end: request_matching_priority
        }
    }
}
