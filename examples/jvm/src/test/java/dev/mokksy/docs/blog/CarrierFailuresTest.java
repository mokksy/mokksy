package dev.mokksy.docs.blog;

// [CLIENT-23, SRV-73]
// snips-start: blog_failures
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.mokksy.client.Mokksy;
import dev.mokksy.client.RegisteredStub;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class CarrierFailuresTest {
    record Checkout(boolean canConfirm, String reason, Integer priceCents) {
        static Checkout unavailable(String reason) {
            return new Checkout(false, reason, null);
        }
    }

    static Checkout checkoutQuote(String baseUrl) throws IOException, InterruptedException {
        var request = HttpRequest.newBuilder(URI.create(baseUrl + "/quote")).timeout(Duration.ofSeconds(1)).build();
        try {
            var response = HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() >= 400) return Checkout.unavailable("carrier-status");
            var price = new ObjectMapper().readTree(response.body()).path("priceCents");
            if (!price.isInt() || price.asInt() < 0) return Checkout.unavailable("invalid-quote");
            return new Checkout(true, null, price.asInt());
        } catch (HttpTimeoutException e) {
            return Checkout.unavailable("carrier-timeout");
        } catch (JsonProcessingException e) {
            return Checkout.unavailable("invalid-quote");
        }
    }
// snips-end: blog_failures

// snips-start: blog_failures_test
    static void check(String baseUrl, RegisteredStub carrier, String reason) throws Exception {
        assertThat(checkoutQuote(baseUrl)).isEqualTo(Checkout.unavailable(reason));
        carrier.verify(1);
    }

    @Test
    void carrierTimeout() throws Exception {
        try (var mokksy = Mokksy.shared().scope()) {
            var carrier = mokksy.get("/quote")
                .replyJson(Map.of("priceCents", 695), r -> r.delay(Duration.ofSeconds(5)));
            check(mokksy.baseUrl(), carrier, "carrier-timeout");
        }
    }

    @Test
    void carrierStatus() throws Exception {
        try (var mokksy = Mokksy.shared().scope()) {
            var carrier = mokksy.get("/quote")
                .replyError(503, e -> e.json(Map.of("error", "temporarily unavailable")));
            check(mokksy.baseUrl(), carrier, "carrier-status");
        }
    }

    @Test
    void invalidQuote() throws Exception {
        try (var mokksy = Mokksy.shared().scope()) {
            var carrier = mokksy.get("/quote").reply(r -> r.body("{\"priceCents\":"));
            check(mokksy.baseUrl(), carrier, "invalid-quote");
        }
    }
}
// snips-end: blog_failures_test
