package dev.mokksy.docs.mokksy.verification

import dev.mokksy.kotlin.client.HttpStub
import dev.mokksy.docs.mokksy.sharedMokksy
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test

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
        // [CLIENT-31]
        runBlocking {
// snips-start: verification_inspect
val stub = mokksy.stub(HttpStub.Method.GET, "/accounts/42").reply("found")

client.get("${mokksy.baseUrl()}/accounts/42")
client.get("${mokksy.baseUrl()}/unknown")

stub.matchCount() shouldBe 1
stub.requests() shouldContain "/accounts/42"            // JSON: requests this stub served
mokksy.unmatchedRequests() shouldContain "/unknown"     // JSON: requests that matched no stub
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
}
