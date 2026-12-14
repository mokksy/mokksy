package dev.mokksy.client;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class OllamaTest {
  MokksyServer mokksy;
  static final HttpClient http = HttpClient.newHttpClient();

  @BeforeEach
  void start() {
    mokksy = MokksyServer.shared().scope();
  }

  @AfterEach
  void stop() {
    mokksy.close();
  }

  private String post(String path, String json) throws Exception {
    var req = HttpRequest.newBuilder(URI.create(mokksy.baseUrl() + path))
        .header("content-type", "application/json").POST(HttpRequest.BodyPublishers.ofString(json)).build();
    return http.send(req, HttpResponse.BodyHandlers.ofString()).body();
  }

  private String chatBody(String model, String user, boolean stream) {
    return "{\"model\":\"" + model + "\",\"stream\":" + stream + ",\"messages\":[{\"role\":\"user\",\"content\":\"" + user + "\"}]}";
  }

  @Test
  void chatSync() throws Exception {
    // [CLIENT-27]
    var model = "llama-" + UUID.randomUUID();
    mokksy.ollama().chat().model(model).stream(false).userMessageContains("hi").replyText("Hello!");
    var body = post("/api/chat", chatBody(model, "say hi", false));
    assertThat(body).contains("\"content\":\"Hello!\"").contains("\"done\":true").contains("\"model\":\"" + model + "\"");
  }

  @Test
  void chatStreamsNdjson() throws Exception {
    // [CLIENT-27]
    var model = "llama-" + UUID.randomUUID();
    mokksy.ollama().chat().model(model).stream(true).delayBetweenChunks(Duration.ofMillis(5)).replyStream(List.of("a", "b"));
    var lines = post("/api/chat", chatBody(model, "go", true)).strip().split("\n");
    // opening chunk + 2 data chunks + closing chunk
    assertThat(lines).hasSize(4);
    assertThat(lines[1]).contains("\"content\":\"a\"").contains("\"done\":false");
    assertThat(lines[3]).contains("\"done\":true").contains("\"done_reason\":\"stop\"");
  }

  @Test
  void generateAndEmbed() throws Exception {
    // [CLIENT-27, CLIENT-28]
    var model = "m-" + UUID.randomUUID();
    mokksy.ollama().generate().model(model).promptContains("joke").replyText("Knock knock");
    assertThat(post("/api/generate", "{\"model\":\"" + model + "\",\"prompt\":\"a joke\",\"stream\":false}"))
        .contains("\"response\":\"Knock knock\"");

    mokksy.ollama().embed().model(model).replyEmbeddings(new float[] {0.1f, 0.2f});
    assertThat(post("/api/embed", "{\"model\":\"" + model + "\",\"input\":[\"x\"]}")).contains("\"embeddings\":[[0.1,0.2]]");
    mokksy.verifyNoUnexpectedRequests();
  }

  @Test
  void replyTextStreamAndErrorSelectByStreamFlag() throws Exception {
    // [CLIENT-36]
    var model = "llama-" + UUID.randomUUID();
    mokksy.ollama().chat().model(model).replyText("buffered");
    mokksy.ollama().chat().model(model).replyStream(List.of("a", "b"));
    var buffered = post("/api/chat", chatBody(model, "x", false));
    var streamed = post("/api/chat", chatBody(model, "x", true));
    var omitted = post("/api/chat", "{\"model\":\"" + model + "\",\"messages\":[{\"role\":\"user\",\"content\":\"x\"}]}");
    assertThat(buffered).contains("buffered");
    assertThat(streamed.strip().split("\n")).hasSize(4);
    assertThat(omitted.strip().split("\n")).hasSize(4);

    mokksy.ollama().chat().model(model).replyError(500, "{\"error\":\"boom\"}", "application/json");
    assertThat(post("/api/chat", chatBody(model, "x", false))).contains("boom");
    assertThat(post("/api/chat", chatBody(model, "x", true))).contains("boom");
  }
}
