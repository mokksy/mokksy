package dev.mokksy.docs.mokksy.firstintegrationtest

import dev.mokksy.kotlin.client.Mokksy
import dev.mokksy.kotlin.client.start
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Test

class FirstIntegrationKotlinTest {
    @Test
    fun `risk check goes through the mock`() {
        // [CLIENT-40, SRV-47]
        runBlocking { riskCheck() }
    }
}

private suspend fun riskCheck() {
// snips-start: first_integration_kotlin
class RiskClient(private val baseUrl: String) {
    fun check(customerId: Int, amount: Int): HttpResponse<String> {
        val request = HttpRequest.newBuilder(URI.create(baseUrl + "/risk/check"))
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString("""{"customerId":$customerId,"amount":$amount}"""))
            .build()
        return HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.ofString())
    }
}

Mokksy.start().use { mokksy ->
    val body = """{"decision":"review"}"""
    val stub = mokksy.post("/risk/check") {
        body("/customerId", 123)
        body("/amount", 2500)
    } reply {
        this.body = body
        status = 202
    }

    val response = RiskClient(mokksy.baseUrl()).check(123, 2500)

    check(response.statusCode() == 202)
    check(response.body() == body)
    mokksy.verifyNoUnexpectedRequests()
    check(stub.matchCount() == 1)
}
// snips-end: first_integration_kotlin
}
