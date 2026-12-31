package dev.mokksy.docs.mokksy.quickstart;

// snips-start: quickstart_java
import dev.mokksy.client.HttpStub;
import dev.mokksy.client.Mokksy;
import dev.mokksy.client.MokksyClient;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;

class MockTest {
    public static void main(String[] args) throws Exception {
        var body = "{\"id\":\"42\",\"status\":\"active\"}";
        try (var mokksy = Mokksy.start()) {
            mokksy.get("/accounts/42")
                .reply(r -> r.status(200).body(body));

            var request = HttpRequest.newBuilder(URI.create(mokksy.baseUrl() + "/accounts/42"))
                .GET().build();
            var response = HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() != 200 || !response.body().equals(body)) {
                throw new AssertionError(response);
            }
        }
    }
}
// snips-end: quickstart_java
