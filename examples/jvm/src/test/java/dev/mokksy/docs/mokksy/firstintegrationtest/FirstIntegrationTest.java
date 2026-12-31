package dev.mokksy.docs.mokksy.firstintegrationtest;

import dev.mokksy.client.HttpStub;
import dev.mokksy.client.Mokksy;
import dev.mokksy.client.MokksyClient;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import org.junit.jupiter.api.Test;

class FirstIntegrationTest {
    @Test
    void riskCheck() throws Exception {
        // [CLIENT-40, SRV-47]
// snips-start: first_integration_java
record RiskClient(String baseUrl) {
    HttpResponse<String> check(int customerId, int amount) throws Exception {
        var request = HttpRequest.newBuilder(URI.create(baseUrl + "/risk/check"))
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(
                "{\"customerId\":%d,\"amount\":%d}".formatted(customerId, amount)))
            .build();
        return HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.ofString());
    }
}

try (var mokksy = Mokksy.start()) {
    var body = "{\"decision\":\"review\"}";
    var stub = mokksy.post("/risk/check")
        .body("/customerId", 123)
        .body("/amount", 2500)
        .reply(r -> r.status(202).body(body));

    var response = new RiskClient(mokksy.baseUrl()).check(123, 2500);

    if (response.statusCode() != 202 || !response.body().equals(body)) {
        throw new AssertionError(response);
    }
    mokksy.verifyNoUnexpectedRequests();
    if (stub.matchCount() != 1) {
        throw new AssertionError("Expected one matching risk request");
    }
}
// snips-end: first_integration_java
    }
}
