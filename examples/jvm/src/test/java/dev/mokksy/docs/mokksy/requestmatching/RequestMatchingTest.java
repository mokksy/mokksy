package dev.mokksy.docs.mokksy.requestmatching;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.mokksy.client.HttpStub;
import dev.mokksy.client.MokksyServer;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class RequestMatchingTest {
    private final MokksyServer mokksy = MokksyServer.shared().scope();
    private final HttpClient httpClient = HttpClient.newHttpClient();

    @AfterEach
    void afterEach() {
        mokksy.reset();
    }

    @Test
    void specificity() throws Exception {
        // [SRV-46, SRV-60]
// snips-start: request_matching_specificity
// Generic: matches any POST to /users
mokksy.stub(HttpStub.Method.POST, "/users").reply("any user");

// Specific: matches only requests whose body contains "admin"
mokksy.stub(HttpStub.Method.POST, "/users").bodyContains("admin").reply("admin user");

var adminRequest = HttpRequest.newBuilder(URI.create(mokksy.baseUrl() + "/users"))
    .POST(HttpRequest.BodyPublishers.ofString("admin"))
    .build();
assertThat(httpClient.send(adminRequest, HttpResponse.BodyHandlers.ofString()).body()).isEqualTo("admin user");

var otherRequest = HttpRequest.newBuilder(URI.create(mokksy.baseUrl() + "/users"))
    .POST(HttpRequest.BodyPublishers.ofString("regular"))
    .build();
assertThat(httpClient.send(otherRequest, HttpResponse.BodyHandlers.ofString()).body()).isEqualTo("any user");
// snips-end: request_matching_specificity
    }

    @Test
    void priority() throws Exception {
        // [SRV-60]
// snips-start: request_matching_priority
// Fallback: any "gpt" model, with a lower priority
mokksy.register("""
    {"method":"POST","path":"/v1/chat/completions","priority":-1,
     "match":[{"path":"/model","contains":"gpt"}],
     "respond":{"kind":"raw","status":400,"body":{"error":"unsupported model"}}}
    """);

// Specific: the default priority is 0
mokksy.stub(HttpStub.Method.POST, "/v1/chat/completions")
    .matchEquals("/model", "\"gpt-6.2-sol\"")
    .reply("gpt-6.2-sol reply");

var specific = httpClient.send(
    HttpRequest.newBuilder(URI.create(mokksy.baseUrl() + "/v1/chat/completions"))
        .POST(HttpRequest.BodyPublishers.ofString("{\"model\":\"gpt-6.2-sol\"}"))
        .build(),
    HttpResponse.BodyHandlers.ofString());
assertThat(specific.statusCode()).isEqualTo(200);

var fallback = httpClient.send(
    HttpRequest.newBuilder(URI.create(mokksy.baseUrl() + "/v1/chat/completions"))
        .POST(HttpRequest.BodyPublishers.ofString("{\"model\":\"gpt-6-luna\"}"))
        .build(),
    HttpResponse.BodyHandlers.ofString());
assertThat(fallback.statusCode()).isEqualTo(400);
// snips-end: request_matching_priority
    }
}
