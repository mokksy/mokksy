package dev.mokksy.docs.mokksy.failuresimulation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.mokksy.client.HttpStub;
import dev.mokksy.client.MokksyServer;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class FailureSimulationTest {
    private final MokksyServer mokksy = MokksyServer.shared().scope();
    private final HttpClient httpClient = HttpClient.newHttpClient();

    @AfterEach
    void afterEach() {
        mokksy.reset();
    }

    @Test
    void delay() throws Exception {
        // [CLIENT-21, SRV-70]
// snips-start: failure_simulation_delay
mokksy.stub(HttpStub.Method.GET, "/slow")
    .delay(Duration.ofSeconds(2))
    .reply("eventually-ok");

var request = HttpRequest.newBuilder(URI.create(mokksy.baseUrl() + "/slow"))
    .timeout(Duration.ofMillis(200))
    .build();

assertThatThrownBy(() -> httpClient.send(request, HttpResponse.BodyHandlers.ofString()))
    .isInstanceOf(HttpTimeoutException.class);
// snips-end: failure_simulation_delay
    }

    @Test
    void chunks() throws Exception {
        // [SRV-75]
// snips-start: failure_simulation_chunks
mokksy.register("""
    {"method":"GET","path":"/slow-stream","respond":{"kind":"stream","framing":"raw","steps":[{"action":"chunk","data":"first\\n"},{"action":"chunk","data":"second\\n","delayMs":500}]}}
    """);

var response = httpClient.send(
    HttpRequest.newBuilder(URI.create(mokksy.baseUrl() + "/slow-stream")).build(),
    HttpResponse.BodyHandlers.ofString());

assertThat(response.body()).isEqualTo("first\nsecond\n");
// snips-end: failure_simulation_chunks
    }

    @Test
    void hang() throws Exception {
        // [SRV-76]
// snips-start: failure_simulation_hang
mokksy.register("""
    {"method":"GET","path":"/never-finishes","respond":{"kind":"live","framing":"sse"}}
    """);

var request = HttpRequest.newBuilder(URI.create(mokksy.baseUrl() + "/never-finishes")).build();
var pending = httpClient.sendAsync(request, HttpResponse.BodyHandlers.ofString());

assertThatThrownBy(() -> pending.get(500, TimeUnit.MILLISECONDS))
    .isInstanceOf(TimeoutException.class);
pending.cancel(true);
// snips-end: failure_simulation_hang
    }

    @Test
    void rate_limit() throws Exception {
        // [SRV-72, SRV-73]
// snips-start: failure_simulation_rate_limit
mokksy.stub(HttpStub.Method.POST, "/payments")
    .reply(new HttpStub.BodyStatus(429), "{\"error\":\"rate_limited\"}", "application/json",
        Map.of("Retry-After", "30"));

var response = httpClient.send(
    HttpRequest.newBuilder(URI.create(mokksy.baseUrl() + "/payments"))
        .POST(HttpRequest.BodyPublishers.noBody())
        .build(),
    HttpResponse.BodyHandlers.ofString());

assertThat(response.statusCode()).isEqualTo(429);
assertThat(response.headers().firstValue("Retry-After")).hasValue("30");
// snips-end: failure_simulation_rate_limit
    }

    @Test
    void malformed() throws Exception {
        // [SRV-76]
// snips-start: failure_simulation_malformed
mokksy.register("""
    {"method":"GET","path":"/malformed-sse","respond":{"kind":"stream","framing":"raw","headers":{"Content-Type":"text/event-stream"},"steps":[{"action":"chunk","data":"data: {invalid json}\\n\\n"}]}}
    """);

var response = httpClient.send(
    HttpRequest.newBuilder(URI.create(mokksy.baseUrl() + "/malformed-sse")).build(),
    HttpResponse.BodyHandlers.ofString());

assertThat(response.body()).isEqualTo("data: {invalid json}\n\n");
// snips-end: failure_simulation_malformed
    }

    @Test
    void partial() throws Exception {
        // [SRV-75]
// snips-start: failure_simulation_partial
mokksy.register("""
    {"method":"GET","path":"/partial-stream","respond":{"kind":"stream","framing":"raw","steps":[{"action":"chunk","data":"first\\n"},{"action":"abort","delayMs":50}]}}
    """);

var request = HttpRequest.newBuilder(URI.create(mokksy.baseUrl() + "/partial-stream")).build();

assertThatThrownBy(() -> httpClient.send(request, HttpResponse.BodyHandlers.ofString()))
    .isInstanceOf(IOException.class);
// snips-end: failure_simulation_partial
    }

    @Test
    void wrongData() {
        // [SRV-145, CLIENT-23]
// snips-start: java_failure_simulation_wrong_data
mokksy.openai().chat().model("gpt-6-luna").replyError(200, """
    {"id": "c", "object": "chat.completion", "created": 0, "model": "gpt-6-luna",
     "choices": [{"index": 0, "finish_reason": "tool_calls", "message": {"role": "assistant", "content": null,
       "tool_calls": [{"id": "call-1", "type": "function",
         "function": {"name": "get_weather", "arguments": "{\\"city\\":"}}]}}]}
    """, "application/json");
// snips-end: java_failure_simulation_wrong_data
    }
}
