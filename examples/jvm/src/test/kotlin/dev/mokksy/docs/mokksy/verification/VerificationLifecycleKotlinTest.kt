package dev.mokksy.docs.mokksy.verification

import dev.mokksy.docs.mokksy.sharedMokksy
import dev.mokksy.kotlin.client.HttpStub
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test

class VerificationLifecycleKotlinTest {
// snips-start: verification_lifecycle
private val mokksy = sharedMokksy.scope()

@AfterEach
suspend fun afterEach() {
    try {
        mokksy.verifyNoUnexpectedRequests()
        mokksy.verifyNoUnmatchedStubs()
    } finally {
        mokksy.reset()
    }
}
// snips-end: verification_lifecycle

    @Test
    fun `verifies matched requests after test`() {
        // [CLIENT-40, CLIENT-41]
        runBlocking {
            mokksy.stub(HttpStub.Method.GET, "/ping").reply("pong")
            HttpClient().use { client ->
                client.get("${mokksy.baseUrl()}/ping").bodyAsText() shouldBe "pong"
            }
        }
    }

    @Test
    fun `resets scope even when verification fails`() {
        // [CLIENT-41, SRV-94]
        runBlocking {
            mokksy.stub(HttpStub.Method.GET, "/unused").reply("unused")
            shouldThrow<AssertionError> { afterEach() }
            mokksy.verifyNoUnmatchedStubs()
        }
    }
}
