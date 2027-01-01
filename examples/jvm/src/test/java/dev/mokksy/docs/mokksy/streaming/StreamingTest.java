package dev.mokksy.docs.mokksy.streaming;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.mokksy.client.HttpStub;
import dev.mokksy.client.Mokksy;
import dev.mokksy.client.MokksyScope;
import dev.mokksy.client.SseScript;
import dev.mokksy.client.StreamScript;
import dev.mokksy.client.StreamStub;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class StreamingTest {
    private final MokksyScope mokksy = Mokksy.shared().scope();
    private final HttpClient httpClient = HttpClient.newHttpClient();

    @AfterEach
    void afterEach() {
        mokksy.reset();
    }

    @Test
    void sse() throws Exception {
        // [CLIENT-60, SRV-75]
// snips-start: streaming_sse
mokksy.sse("/sse").replyScript(new SseScript()
    .send("One", Duration.ofMillis(200))
    .send("Two", Duration.ofMillis(50)));

var response = httpClient.send(
    HttpRequest.newBuilder(URI.create(mokksy.baseUrl() + "/sse"))
        .POST(HttpRequest.BodyPublishers.noBody())
        .build(),
    HttpResponse.BodyHandlers.ofString());

assertThat(response.statusCode()).isEqualTo(200);
assertThat(response.headers().firstValue("Content-Type")).hasValueSatisfying(
    type -> assertThat(type).startsWith("text/event-stream"));
assertThat(response.body()).containsSubsequence("data: One", "data: Two");
// snips-end: streaming_sse
    }

    @Test
    void live() throws Exception {
        // [CLIENT-61, CLIENT-63]
// snips-start: streaming_live
var events = mokksy.sse("/sse-ll").replyLive();

var request = HttpRequest.newBuilder(URI.create(mokksy.baseUrl() + "/sse-ll"))
    .POST(HttpRequest.BodyPublishers.noBody())
    .build();
var pending = httpClient.sendAsync(request, HttpResponse.BodyHandlers.ofString());

// the stream stays open until the test closes it
var live = events.awaitConnection(Duration.ofSeconds(5));
live.send("heartbeat");
live.close();

assertThat(pending.join().body()).contains("data: heartbeat");
// snips-end: streaming_live
    }

    @Test
    void raw() throws Exception {
        // [SRV-76]
// snips-start: streaming_raw
mokksy.stream("/download")
    .framing(StreamStub.Framing.RAW)
    .replyScript(new StreamScript()
        .send("part-1\n")
        .send("part-2\n", Duration.ofMillis(50)));

var response = httpClient.send(
    HttpRequest.newBuilder(URI.create(mokksy.baseUrl() + "/download"))
        .POST(HttpRequest.BodyPublishers.noBody())
        .build(),
    HttpResponse.BodyHandlers.ofString());

assertThat(response.body()).isEqualTo("part-1\npart-2\n");
// snips-end: streaming_raw
    }
}
