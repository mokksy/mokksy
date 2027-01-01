package dev.mokksy.docs.blog;

// [CLIENT-40, SRV-47]
// snips-start: blog_delivery_quote
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.mokksy.client.Mokksy;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class DeliveryQuoteTest {
    record Quote(String service, int priceCents, String currency) {}

    static Quote quoteDelivery(String baseUrl, String postalCode, int weightGrams) throws Exception {
        var json = new ObjectMapper();
        var body = json.writeValueAsString(Map.of(
            "destination", Map.of("postal_code", postalCode), "weight_grams", weightGrams));
        var request = HttpRequest.newBuilder(URI.create(baseUrl + "/v1/rates"))
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(body))
            .build();
        var response = HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() != 200) {
            throw new IllegalStateException("Carrier returned HTTP " + response.statusCode());
        }
        var rate = json.readTree(response.body());
        return new Quote(rate.path("service").asText(), rate.path("amount_minor").asInt(), rate.path("currency").asText());
    }
// snips-end: blog_delivery_quote

// snips-start: blog_delivery_quote_test
    @Test
    void quotesStandardDelivery() throws Exception {
        try (var mokksy = Mokksy.shared().scope()) {
            var carrier = mokksy.post("/v1/rates")
                .replyJson(Map.of("service", "standard", "amount_minor", 695, "currency", "EUR"));

            assertThat(quoteDelivery(mokksy.baseUrl(), "10111", 750)).isEqualTo(new Quote("standard", 695, "EUR"));
            carrier.verify(1);
            mokksy.verifyNoUnexpectedRequests();
            var request = carrier.requests().get(0);
            assertThat(request.body("/destination/postal_code")).isEqualTo("10111");
            assertThat(request.body("/weight_grams", Integer.class)).isEqualTo(750);
        }
    }
}
// snips-end: blog_delivery_quote_test
