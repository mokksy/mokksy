package dev.mokksy.client;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class StreamingTest {
  MokksyClient mokksy;
  static final HttpClient http = HttpClient.newHttpClient();

  @BeforeEach
  void start() {
    mokksy = Mokksy.shared().scope();
  }

  @AfterEach
  void stop() {
    mokksy.close();
  }

  private HttpResponse<InputStream> open(String path) throws Exception {
    return http.send(HttpRequest.newBuilder(URI.create(mokksy.baseUrl() + path))
        .POST(HttpRequest.BodyPublishers.ofString("{}")).build(), HttpResponse.BodyHandlers.ofInputStream());
  }

  @Test
  void scriptDeliversEventsCommentsAndRawBytesInOrder() throws Exception {
    // [CLIENT-60, CLIENT-125]
    var path = "/script-" + UUID.randomUUID();
    mokksy.sse(path).replyScript(new SseScript()
        .comment("hi")
        .send("one", e -> e.event("delta").id("1").retry(Duration.ofSeconds(1)))
        .send(Map.of("n", 2), Duration.ofMillis(30))
        .sendRaw("data: cut")
        .error("boom"));

    var body = new String(open(path).body().readAllBytes());

    assertThat(body).isEqualTo(": hi\nevent: delta\nid: 1\nretry: 1000\ndata: one\n\ndata: {\"n\":2}\n\n"
        + "data: cutevent: error\ndata: boom\n\n");
  }

  @Test
  void scriptBytesAndDelayedErrorsTakeEventFields() throws Exception {
    // [CLIENT-60, CLIENT-112]
    var path = "/fields-" + UUID.randomUUID();
    mokksy.sse(path).replyScript(new SseScript()
        .sendBytes("a".getBytes(), e -> e.id("1"))
        .sendBytes("b".getBytes(), Duration.ofMillis(10), e -> e.event("delta"))
        .error("boom", Duration.ofMillis(10), e -> e.id("2")));

    var body = new String(open(path).body().readAllBytes());

    assertThat(body).isEqualTo("id: 1\ndata: a\n\nevent: delta\ndata: b\n\nevent: error\nid: 2\ndata: boom\n\n");
  }

  @Test
  void sseStubAnswersGet() throws Exception {
    // [CLIENT-125]
    var path = "/get-" + UUID.randomUUID();
    mokksy.sse(path).replyScript(new SseScript().send("one"));

    var response = http.send(HttpRequest.newBuilder(URI.create(mokksy.baseUrl() + path)).build(),
        HttpResponse.BodyHandlers.ofString());

    assertThat(response.body()).isEqualTo("data: one\n\n");
    assertThat(response.headers().firstValue("content-type")).contains("text/event-stream");
  }

  @Test
  void scriptAbortBreaksTheConnection() throws Exception {
    // [CLIENT-60]
    var path = "/abort-" + UUID.randomUUID();
    mokksy.stream(path).replyScript(new StreamScript().send("one").abort(Duration.ZERO));

    var in = open(path).body();

    assertThatThrownBy(in::readAllBytes).isInstanceOf(IOException.class);
  }

  @Test
  void liveStreamForwardsWhatTheTestPushes() throws Exception {
    // [CLIENT-61]
    var path = "/live-" + UUID.randomUUID();
    var stub = mokksy.stream(path).framing(StreamStub.Framing.NDJSON).replyLive();
    var response = open(path);
    var live = stub.awaitConnection(Duration.ofSeconds(5));

    live.send(Map.of("n", 1)).sendRaw("{").send(Map.of("n", 2));
    live.close();

    assertThat(new String(response.body().readAllBytes())).isEqualTo("{\"n\":1}\n{{\"n\":2}\n");
  }

  @Test
  void liveSseSendsEventsCommentsAndErrors() throws Exception {
    // [CLIENT-63, CLIENT-125, CLIENT-126]
    var path = "/live-sse-" + UUID.randomUUID();
    var stub = mokksy.sse(path).replyLive();
    var response = open(path);
    var live = stub.awaitConnection(Duration.ofSeconds(5));

    // a helper for any stream takes the SSE one, and a chain keeps its type
    sendA(live);
    live.send("b").comment("still here").error("boom", e -> e.id("2")).sendRaw("x");
    live.close();

    assertThat(new String(response.body().readAllBytes()))
        .isEqualTo("data: a\n\ndata: b\n\n: still here\nevent: error\nid: 2\ndata: boom\n\nx");
  }

  private static void sendA(LiveStream stream) {
    stream.send("a");
  }

  @Test
  void eachStubFindsItsOwnConnectionsOneByOne() throws Exception {
    // [CLIENT-126]
    var path = "/two-" + UUID.randomUUID();
    var first = mokksy.sse(path).header("x-n", "1").replyLive();
    var second = mokksy.sse(path).header("x-n", "2").replyLive();
    var two = openAs(path, "2");
    var one = openAs(path, "1");
    var again = openAs(path, "1");

    var a = first.awaitConnection(Duration.ofSeconds(5));
    var b = first.awaitConnection(Duration.ofSeconds(5));
    var c = second.awaitConnection(Duration.ofSeconds(5));

    assertThat(a.id()).isNotEqualTo(b.id());
    a.send("a").close();
    b.send("b").close();
    c.send("c").close();
    assertThat(new String(two.join().body().readAllBytes())).isEqualTo("data: c\n\n");
    assertThat(java.util.List.of(new String(one.join().body().readAllBytes()),
        new String(again.join().body().readAllBytes()))).containsExactlyInAnyOrder("data: a\n\n", "data: b\n\n");
    assertThatThrownBy(() -> first.awaitConnection(Duration.ofMillis(100)))
        .isInstanceOf(IllegalStateException.class).hasMessageContaining("No connection of stub " + first.id());
  }

  private java.util.concurrent.CompletableFuture<HttpResponse<InputStream>> openAs(String path, String n) {
    return http.sendAsync(HttpRequest.newBuilder(URI.create(mokksy.baseUrl() + path)).header("x-n", n).build(),
        HttpResponse.BodyHandlers.ofInputStream());
  }

  @Test
  void liveStreamAbortBreaksTheConnection() throws Exception {
    // [CLIENT-63]
    var path = "/live-abort-" + UUID.randomUUID();
    var stub = mokksy.stream(path).replyLive();
    var response = open(path);

    stub.awaitConnection(Duration.ofSeconds(5)).abort();

    assertThatThrownBy(response.body()::readAllBytes).isInstanceOf(IOException.class);
  }
}
