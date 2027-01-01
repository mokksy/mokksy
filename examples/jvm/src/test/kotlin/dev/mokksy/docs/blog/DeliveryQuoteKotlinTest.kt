package dev.mokksy.docs.blog

// [CLIENT-40, SRV-47]
// snips-start: blog_delivery_quote
import dev.mokksy.kotlin.client.Mokksy
import dev.mokksy.kotlin.client.shared
import io.kotest.matchers.shouldBe
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import org.junit.jupiter.api.Test

data class Quote(val service: String, val priceCents: Int, val currency: String)

fun quoteDelivery(baseUrl: String, postalCode: String, weightGrams: Int): Quote {
    val body = buildJsonObject {
        putJsonObject("destination") { put("postal_code", postalCode) }
        put("weight_grams", weightGrams)
    }
    val request = HttpRequest.newBuilder(URI.create("$baseUrl/v1/rates"))
        .header("Content-Type", "application/json")
        .POST(HttpRequest.BodyPublishers.ofString(body.toString()))
        .build()
    val response = HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.ofString())
    check(response.statusCode() == 200) { "Carrier returned HTTP ${response.statusCode()}" }
    val rate = Json.parseToJsonElement(response.body()).jsonObject
    return Quote(
        service = rate.getValue("service").jsonPrimitive.content,
        priceCents = rate.getValue("amount_minor").jsonPrimitive.int,
        currency = rate.getValue("currency").jsonPrimitive.content,
    )
}
// snips-end: blog_delivery_quote

// snips-start: blog_delivery_quote_test
class DeliveryQuoteKotlinTest {
    @Test
    fun `quotes standard delivery for the requested parcel`(): Unit = runBlocking {
        Mokksy.shared().scope().use { mokksy ->
            val carrier = mokksy.post("/v1/rates")
                .replyJson(mapOf("service" to "standard", "amount_minor" to 695, "currency" to "EUR"))

            quoteDelivery(mokksy.baseUrl(), "10111", 750) shouldBe Quote("standard", 695, "EUR")
            carrier.verify(1)
            mokksy.verifyNoUnexpectedRequests()
            val request = carrier.requests().single()
            request.body("/destination/postal_code") shouldBe JsonPrimitive("10111")
            request.body("/weight_grams") shouldBe JsonPrimitive(750)
        }
    }
}
// snips-end: blog_delivery_quote_test
