package dev.mokksy.docs.blog

// [CLIENT-23, SRV-73]
// snips-start: blog_failures
import dev.mokksy.kotlin.client.Mokksy
import dev.mokksy.kotlin.client.shared
import dev.mokksy.kotlin.client.RegisteredStub
import io.kotest.matchers.shouldBe
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.net.http.HttpTimeoutException
import java.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull
import org.junit.jupiter.api.Test

data class Checkout(val canConfirm: Boolean, val reason: String? = null, val priceCents: Int? = null)

private fun unavailable(reason: String) = Checkout(canConfirm = false, reason = reason)

fun checkoutQuote(baseUrl: String): Checkout {
    val request = HttpRequest.newBuilder(URI.create("$baseUrl/quote")).timeout(Duration.ofSeconds(1)).build()
    return try {
        val response = HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.ofString())
        if (response.statusCode() >= 400) return unavailable("carrier-status")
        val quote = Json.parseToJsonElement(response.body()) as? JsonObject
        val price = (quote?.get("priceCents") as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull
        if (price == null || price < 0) unavailable("invalid-quote") else Checkout(true, priceCents = price)
    } catch (_: HttpTimeoutException) {
        unavailable("carrier-timeout")
    } catch (_: SerializationException) {
        unavailable("invalid-quote")
    }
}
// snips-end: blog_failures

// snips-start: blog_failures_test
class CarrierFailuresKotlinTest {
    private suspend fun check(baseUrl: String, carrier: RegisteredStub, reason: String) {
        checkoutQuote(baseUrl) shouldBe unavailable(reason)
        carrier.verify(1)
    }

    @Test
    fun `carrier timeout`(): Unit = runBlocking {
        Mokksy.shared().scope().use { mokksy ->
            val carrier = mokksy.get("/quote").replyJson(mapOf("priceCents" to 695)) { delay = 5.seconds }
            check(mokksy.baseUrl(), carrier, "carrier-timeout")
        }
    }

    @Test
    fun `carrier status`(): Unit = runBlocking {
        Mokksy.shared().scope().use { mokksy ->
            val carrier = mokksy.get("/quote").replyError(503) { json = mapOf("error" to "temporarily unavailable") }
            check(mokksy.baseUrl(), carrier, "carrier-status")
        }
    }

    @Test
    fun `invalid quote`(): Unit = runBlocking {
        Mokksy.shared().scope().use { mokksy ->
            val carrier = mokksy.get("/quote") reply { body = """{"priceCents":""" }
            check(mokksy.baseUrl(), carrier, "invalid-quote")
        }
    }
}
// snips-end: blog_failures_test
