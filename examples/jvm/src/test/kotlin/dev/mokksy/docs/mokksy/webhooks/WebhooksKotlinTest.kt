package dev.mokksy.docs.mokksy.webhooks

import dev.mokksy.docs.mokksy.sharedMokksy
import dev.mokksy.kotlin.client.EventQuery
import dev.mokksy.kotlin.client.HttpStub
import io.kotest.matchers.shouldBe
import io.ktor.client.HttpClient
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.http.ContentType
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonPrimitive
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test

class WebhooksKotlinTest {
    private val mokksy = sharedMokksy.scope()
    private val client = HttpClient()

    @AfterEach
    fun afterEach() {
        client.close()
        mokksy.close()
    }

    /** Stands in for the code under test, which notifies a subscriber. */
    private suspend fun shipOrder(webhookUrl: String): Boolean =
        client
            .post(webhookUrl) {
                contentType(ContentType.Application.Json)
                header("x-signature", "sha256=abc")
                setBody("""{"event":"order.shipped","orderId":"42"}""")
            }.status
            .isSuccess()

    /** Stands in for the code under test, which retries once. */
    private suspend fun shipOrderWithRetry(webhookUrl: String) {
        if (!shipOrder(webhookUrl)) shipOrder(webhookUrl)
    }

    @Test
    fun `receive`() {
        // [CLIENT-80]
        runBlocking {
// snips-start: webhooks_receive
mokksy.stub(HttpStub.Method.POST, "/hooks/orders").reply(204)

shipOrder("${mokksy.baseUrl()}/hooks/orders") // your code

val webhook = mokksy.awaitEvent(
    EventQuery.request("/hooks/orders").matchEquals("/event", "\"order.shipped\""),
)
webhook.request.headers["x-signature"] shouldBe "sha256=abc"
// snips-end: webhooks_receive
        }
    }

    @Test
    fun `retry`() {
        // [CLIENT-80, CLIENT-81, SRV-61]
        runBlocking {
// snips-start: webhooks_retry
mokksy.stub(HttpStub.Method.POST, "/hooks/orders").once().reply(503)
val accepted = mokksy.stub(HttpStub.Method.POST, "/hooks/orders").reply(204)

shipOrderWithRetry("${mokksy.baseUrl()}/hooks/orders") // your code

accepted.awaitRequests(1)
mokksy.verifyEvents(EventQuery.request("/hooks/orders"), 2)
// snips-end: webhooks_retry
        }
    }

    @Test
    fun `send`() {
        // [SRV-163, SRV-164, SRV-169]
        runBlocking {
mokksy.stub(HttpStub.Method.POST, "/app/payment-hook").reply(204)
val appUrl = "${mokksy.baseUrl()}/app"
// snips-start: webhooks_send
// appUrl is the address of your application
mokksy.register(
    """
    {
      "method": "POST",
      "path": "/payments",
      "respond": {"kind": "raw", "status": 202, "body": {"id": "pay_1", "status": "pending"}},
      "then": [{
        "action": "webhook",
        "url": "$appUrl/payment-hook",
        "headers": {"x-signature": "sha256=abc"},
        "data": {"id": "pay_1", "status": "paid"},
        "delayMs": 200
      }]
    }
    """,
)

client.post("${mokksy.baseUrl()}/payments") // your code calls the provider

// Your application has answered the webhook; now check what it did
mokksy.awaitEvent(EventQuery.any().where { it.type == "webhookReply" })
// snips-end: webhooks_send
val received = mokksy.awaitEvent(EventQuery.request("/app/payment-hook"))
received.request.body("/status") shouldBe JsonPrimitive("paid")
        }
    }
}
