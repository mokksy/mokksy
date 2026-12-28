package dev.mokksy.docs.mokksy.webhooks;

import static org.assertj.core.api.Assertions.assertThat;

import dev.mokksy.client.EventQuery;
import dev.mokksy.client.HttpStub;
import dev.mokksy.client.MokksyServer;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class WebhooksTest {
    private final MokksyServer mokksy = MokksyServer.shared().scope();
    private final HttpClient httpClient = HttpClient.newHttpClient();

    @AfterEach
    void afterEach() {
        mokksy.reset();
    }

    private int post(String url, String body) throws Exception {
        var request = HttpRequest.newBuilder(URI.create(url))
            .header("content-type", "application/json")
            .header("x-signature", "sha256=abc")
            .POST(HttpRequest.BodyPublishers.ofString(body))
            .build();
        return httpClient.send(request, HttpResponse.BodyHandlers.discarding()).statusCode();
    }

    /** Stands in for the code under test, which notifies a subscriber. */
    private int shipOrder(String webhookUrl) throws Exception {
        return post(webhookUrl, "{\"event\":\"order.shipped\",\"orderId\":\"42\"}");
    }

    /** Stands in for the code under test, which retries once. */
    private void shipOrderWithRetry(String webhookUrl) throws Exception {
        if (shipOrder(webhookUrl) >= 400) shipOrder(webhookUrl);
    }

    @Test
    void receive() throws Exception {
        // [CLIENT-80]
// snips-start: webhooks_receive
mokksy.stub(HttpStub.Method.POST, "/hooks/orders").reply(204);

shipOrder(mokksy.baseUrl() + "/hooks/orders"); // your code

var webhook = mokksy.awaitEvent(
    EventQuery.request("/hooks/orders").matchEquals("/event", "\"order.shipped\""));
assertThat(webhook.request().headers()).containsEntry("x-signature", "sha256=abc");
// snips-end: webhooks_receive
    }

    @Test
    void retry() throws Exception {
        // [CLIENT-80, CLIENT-81, SRV-61]
// snips-start: webhooks_retry
mokksy.stub(HttpStub.Method.POST, "/hooks/orders").once().reply(503);
var accepted = mokksy.stub(HttpStub.Method.POST, "/hooks/orders").reply(204);

shipOrderWithRetry(mokksy.baseUrl() + "/hooks/orders"); // your code

accepted.awaitRequests(1);
mokksy.verifyEvents(EventQuery.request("/hooks/orders"), 2);
// snips-end: webhooks_retry
    }

    @Test
    void send() throws Exception {
        // [SRV-163, SRV-164, SRV-169]
mokksy.stub(HttpStub.Method.POST, "/app/payment-hook").reply(204);
var appUrl = mokksy.baseUrl() + "/app";
// snips-start: webhooks_send
// appUrl is the address of your application
mokksy.register("""
    {
      "method": "POST",
      "path": "/payments",
      "respond": {"kind": "raw", "status": 202, "body": {"id": "pay_1", "status": "pending"}},
      "then": [{
        "action": "webhook",
        "url": "%s/payment-hook",
        "headers": {"x-signature": "sha256=abc"},
        "data": {"id": "pay_1", "status": "paid"},
        "delayMs": 200
      }]
    }
    """.formatted(appUrl));

post(mokksy.baseUrl() + "/payments", "{}"); // your code calls the provider

// Your application has answered the webhook; now check what it did
mokksy.awaitEvent(EventQuery.any().where(event -> event.type().equals("webhookReply")));
// snips-end: webhooks_send
var received = mokksy.awaitEvent(EventQuery.request("/app/payment-hook"));
assertThat(received.request().body("/status")).isEqualTo("paid");
    }
}
