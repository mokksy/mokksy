package dev.mokksy.docs.mokksy.ktorintegration

import dev.mokksy.kotlin.client.HttpStub
import dev.mokksy.docs.mokksy.sharedMokksy
import io.kotest.matchers.shouldBe
import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import io.ktor.server.testing.testApplication
import kotlinx.coroutines.isActive
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Test

class RiskAppTest {
    @Test
    fun `app returns the upstream decision`() {
        // [CLIENT-40]
        runBlocking {
// snips-start: ktor_test
sharedMokksy.withScope { mokksy ->
    mokksy.stub(HttpStub.Method.GET, "/risk/42")
        .reply("""{"decision":"approve"}""", contentType = "application/json")

    testApplication {
        application { riskModule(riskApiUrl = mokksy.baseUrl()) }

        val response = client.get("/customers/42/risk")

        response.status shouldBe HttpStatusCode.OK
        response.bodyAsText() shouldBe """{"decision":"approve"}"""
    }
    mokksy.verifyNoUnexpectedRequests()
}
// snips-end: ktor_test
        }
    }

    @Test
    fun `app reports an upstream failure`() {
        // [CLIENT-40]
        runBlocking {
// snips-start: ktor_failure
sharedMokksy.withScope { mokksy ->
    mokksy.stub(HttpStub.Method.GET, "/risk/42").reply(status = 503)

    testApplication {
        application { riskModule(riskApiUrl = mokksy.baseUrl()) }

        client.get("/customers/42/risk").status shouldBe HttpStatusCode.BadGateway
    }
}
// snips-end: ktor_failure
        }
    }

    @Test
    fun `app leaves an injected client open on shutdown`() {
        // [CLIENT-40]
        runBlocking {
            sharedMokksy.withScope { mokksy ->
                mokksy.stub(HttpStub.Method.GET, "/risk/42").reply("ok")
                HttpClient().use { shared ->
                    testApplication {
                        application { riskModule(mokksy.baseUrl(), shared) }
                        client.get("/customers/42/risk").status shouldBe HttpStatusCode.OK
                    }

                    shared.isActive shouldBe true
                }
                mokksy.verifyNoUnexpectedRequests()
            }
        }
    }
}
