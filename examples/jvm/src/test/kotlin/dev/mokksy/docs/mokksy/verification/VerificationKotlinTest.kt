package dev.mokksy.docs.mokksy.verification

import dev.mokksy.kotlin.client.EventQuery
import dev.mokksy.kotlin.client.HttpStub
import dev.mokksy.docs.mokksy.sharedMokksy
import io.kotest.matchers.shouldBe
import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.request.post
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import kotlin.time.Duration.Companion.milliseconds

class VerificationKotlinTest {
    private val mokksy = sharedMokksy.scope()
    private val client = HttpClient()

    @AfterEach
    fun afterEach() {
        client.close()
        mokksy.close()
    }

    @Test
    fun `unmatched_stubs`() {
        // [CLIENT-41]
        runBlocking {
mokksy.stub(HttpStub.Method.GET, "/used").reply("ok")
client.get("${mokksy.baseUrl()}/used")
// snips-start: verification_unmatched_stubs
// Fails if any stub has never been matched
mokksy.verifyNoUnmatchedStubs()
// snips-end: verification_unmatched_stubs
        }
    }

    @Test
    fun `unexpected_requests`() {
        // [CLIENT-40]
        runBlocking {
// snips-start: verification_unexpected_requests
// Fails if any request arrived with no matching stub
mokksy.verifyNoUnexpectedRequests()
// snips-end: verification_unexpected_requests
        }
    }

    @Test
    fun `inspect`() {
        // [CLIENT-31, CLIENT-34, CLIENT-35]
        runBlocking {
// snips-start: verification_inspect
val stub = mokksy.stub(HttpStub.Method.GET, "/accounts/42").reply("found")

client.get("${mokksy.baseUrl()}/accounts/42")
client.get("${mokksy.baseUrl()}/unknown")

stub.verify(1)                                          // served exactly one request
stub.requests().first().path shouldBe "/accounts/42"
mokksy.unmatchedRequests().first().path shouldBe "/unknown" // matched no stub
// snips-end: verification_inspect
        }
    }

    @Test
    fun `reset`() {
        // [SRV-94]
        runBlocking {
// snips-start: verification_reset
// Clears the stubs and the journal of this client's scope
mokksy.reset()
// snips-end: verification_reset
        }
    }

    @Test
    fun `events`() {
        // [CLIENT-80, CLIENT-81]
        runBlocking {
mokksy.stub(HttpStub.Method.POST, "/authorize").reply("ok")
mokksy.stub(HttpStub.Method.POST, "/capture").reply("ok")
client.post("${mokksy.baseUrl()}/authorize")
client.post("${mokksy.baseUrl()}/capture")
// snips-start: verification_events
// Waits up to 5 seconds for the request
val captured = mokksy.awaitEvent(EventQuery.request("/capture"))
captured.request.method shouldBe "POST"

mokksy.verifyOrder(EventQuery.request("/authorize"), EventQuery.request("/capture"))
mokksy.verifyNoEvents(EventQuery.request("/refund"), 100.milliseconds)
// snips-end: verification_events
        }
    }
}
