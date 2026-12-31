package dev.mokksy.docs.mokksy.stubbing;

import static org.assertj.core.api.Assertions.assertThat;

import dev.mokksy.client.HttpStub;
import dev.mokksy.client.Mokksy;
import dev.mokksy.client.MokksyScope;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class StubbingTest {
    private final MokksyScope mokksy = Mokksy.shared().scope();
    private final HttpClient httpClient = HttpClient.newHttpClient();

    @AfterEach
    void afterEach() {
        mokksy.reset();
    }

    @Test
    void get() throws Exception {
        // [SRV-42, SRV-73]
// snips-start: stubbing_get
// given
var expectedResponse = "{\"response\": \"Pong\"}";

mokksy.get("/ping")
    .header("Foo", "bar")
    .reply(r -> r.status(200).body(expectedResponse));

// when
var response = httpClient.send(
    HttpRequest.newBuilder(URI.create(mokksy.baseUrl() + "/ping"))
        .header("Foo", "bar")
        .build(),
    HttpResponse.BodyHandlers.ofString());

// then
assertThat(response.statusCode()).isEqualTo(200);
assertThat(response.body()).isEqualTo(expectedResponse);
// snips-end: stubbing_get
    }

    @Test
    void not_found() throws Exception {
        // [SRV-63]
mokksy.get("/ping").header("Foo", "bar").replyText("Pong");
// snips-start: stubbing_not_found
// Request with the wrong header value
var notFound = httpClient.send(
    HttpRequest.newBuilder(URI.create(mokksy.baseUrl() + "/ping"))
        .header("Foo", "baz")
        .build(),
    HttpResponse.BodyHandlers.ofString());

assertThat(notFound.statusCode()).isEqualTo(404);
// snips-end: stubbing_not_found
    }

    @Test
    void post() throws Exception {
        // [SRV-46, SRV-72]
// snips-start: stubbing_post
// given
var expectedBody = "{\"id\":\"42\",\"name\":\"thing-42\"}";

mokksy.post("/things")
    .bodyContains("\"42\"")
    .reply(r -> r.status(201).body(expectedBody).header("Location", "/things/42").header("Foo", "bar"));

// when
var response = httpClient.send(
    HttpRequest.newBuilder(URI.create(mokksy.baseUrl() + "/things"))
        .header("Content-Type", "application/json")
        .POST(HttpRequest.BodyPublishers.ofString("{\"id\":\"42\"}"))
        .build(),
    HttpResponse.BodyHandlers.ofString());

// then
assertThat(response.statusCode()).isEqualTo(201);
assertThat(response.body()).isEqualTo(expectedBody);
assertThat(response.headers().firstValue("Location")).hasValue("/things/42");
assertThat(response.headers().firstValue("Foo")).hasValue("bar");
// snips-end: stubbing_post
    }

    @Test
    void body() throws Exception {
        // [SRV-47, SRV-49]
// snips-start: stubbing_body
mokksy.post("/items")
    .body("/name", "widget")
    .body("/quantity", 3)
    .reply(r -> r.status(201).body("accepted").header("content-type", "text/plain"));

var response = httpClient.send(
    HttpRequest.newBuilder(URI.create(mokksy.baseUrl() + "/items"))
        .header("Content-Type", "application/json")
        .POST(HttpRequest.BodyPublishers.ofString("{\"name\":\"widget\",\"quantity\":3}"))
        .build(),
    HttpResponse.BodyHandlers.ofString());

assertThat(response.statusCode()).isEqualTo(201);
assertThat(response.body()).isEqualTo("accepted");
// snips-end: stubbing_body
    }

    @Test
    void status() throws Exception {
        // [SRV-73]
// snips-start: stubbing_status
mokksy.delete("/accounts/42").replyStatus(204);

var response = httpClient.send(
    HttpRequest.newBuilder(URI.create(mokksy.baseUrl() + "/accounts/42")).DELETE().build(),
    HttpResponse.BodyHandlers.ofString());

assertThat(response.statusCode()).isEqualTo(204);
// snips-end: stubbing_status
    }

    @Test
    void once() throws Exception {
        // [SRV-61]
// snips-start: stubbing_once
mokksy.get("/token").once().replyText("test-token");

var request = HttpRequest.newBuilder(URI.create(mokksy.baseUrl() + "/token")).build();

var first = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
assertThat(first.statusCode()).isEqualTo(200);

var second = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
assertThat(second.statusCode()).isEqualTo(404);
// snips-end: stubbing_once
    }
}
