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
  void scriptDeliversChunksAndErrorsInOrder() throws Exception {
    // [CLIENT-60]
    var path = "/script-" + UUID.randomUUID();
    mokksy.stream(path).replyScript(new StreamScript()
        .send("one")
        .send(Map.of("n", 2), Duration.ofMillis(30))
        .error("boom", Duration.ZERO));

    var body = new String(open(path).body().readAllBytes());

    assertThat(body).isEqualTo("data: one\n\ndata: {\"n\":2}\n\nevent: error\ndata: boom\n\n");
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
    mokksy.stream(path).framing(StreamStub.Framing.NDJSON).replyLive();
    var response = open(path);
    var live = mokksy.awaitLiveStream(path, Duration.ofSeconds(5));

    live.send(Map.of("n", 1)).send(Map.of("n", 2));
    live.close();

    assertThat(new String(response.body().readAllBytes())).isEqualTo("{\"n\":1}\n{\"n\":2}\n");
  }

  @Test
  void liveStreamSendsErrorFrames() throws Exception {
    // [CLIENT-63]
    var path = "/live-error-" + UUID.randomUUID();
    mokksy.stream(path).replyLive();
    var response = open(path);
    var live = mokksy.awaitLiveStream(path, Duration.ofSeconds(5));

    live.send("a").error("boom");
    live.close();

    assertThat(new String(response.body().readAllBytes())).isEqualTo("data: a\n\nevent: error\ndata: boom\n\n");
  }

  @Test
  void liveStreamAbortBreaksTheConnection() throws Exception {
    // [CLIENT-63]
    var path = "/live-abort-" + UUID.randomUUID();
    mokksy.stream(path).replyLive();
    var response = open(path);

    mokksy.awaitLiveStream(path, Duration.ofSeconds(5)).abort();

    assertThatThrownBy(response.body()::readAllBytes).isInstanceOf(IOException.class);
  }
}
