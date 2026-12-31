package dev.mokksy.client;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.openai.client.OpenAIClient;
import com.openai.client.okhttp.OpenAIOkHttpClient;
import com.openai.models.embeddings.EmbeddingCreateParams;
import com.openai.models.moderations.ModerationCreateParams;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.UUID;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class BuildersTest {
  static final HttpClient http = HttpClient.newHttpClient();

  MokksyClient mokksy;
  String model;

  @BeforeEach
  void start() {
    mokksy = Mokksy.shared().scope();
    model = "model-" + UUID.randomUUID();
  }

  @AfterEach
  void stop() {
    mokksy.close();
  }

  private OpenAIClient openai() {
    return OpenAIOkHttpClient.builder().baseUrl(mokksy.baseUrl() + "/v1").apiKey("test").maxRetries(0).build();
  }

  /** Posts a body the stub should accept, then the same body with {@code from} replaced, which it should not. */
  private void assertServesOnly(RegisteredStub stub, String path, String body, String from, String to) throws Exception {
    assertThat(post(path, body)).isEqualTo(200);
    assertThat(post(path, body.replace(from, to))).isEqualTo(404);
    stub.verify(1);
  }

  private int post(String path, String body) throws Exception {
    var request = HttpRequest.newBuilder(URI.create(mokksy.baseUrl() + path)).POST(HttpRequest.BodyPublishers.ofString(body)).build();
    return http.send(request, HttpResponse.BodyHandlers.ofString()).statusCode();
  }

  @Test
  void openaiEmbeddingsReachTheSdk() {
    // [CLIENT-27, SRV-82]
    mokksy.openai().embeddings().model(model).inputContains("hello").replyEmbeddings(new float[] {0.25f, 0.5f});

    var client = openai();
    try {
      var reply = client.embeddings().create(EmbeddingCreateParams.builder().model(model).input("say hello").build());
      assertThat(reply.dataOrThrow()).hasSize(1);
      assertThat(reply.dataOrThrow().get(0).embeddingOrThrow()).containsExactly(0.25f, 0.5f);
    } finally {
      client.close();
    }
  }

  @Test
  void replyTextIsGivenOnlyOnceForEveryProvider() {
    // [CLIENT-102]
    var shared = Mokksy.shared(); // not the scope, which would report these unfinished builders on close
    for (ThrowingCallable twice : new ThrowingCallable[] {
        () -> shared.openai().chat().replyText("a", r -> r.text("b")),
        () -> shared.openai().responses().replyText("a", r -> r.text("b")),
        () -> shared.gemini().generateContent().replyText("a", r -> r.text("b")),
        () -> shared.ollama().chat().replyText("a", r -> r.text("b")),
        () -> shared.ollama().generate().replyText("a", r -> r.text("b"))}) {
      assertThatThrownBy(twice).isInstanceOf(IllegalStateException.class).hasMessage("The reply already has a text");
    }
  }

  @Test
  void openaiModerationReachesTheSdk() {
    // [CLIENT-27, SRV-82]
    mokksy.openai().moderations().model(model).inputContains("fight").reply(r -> r.flagged(true).category("violence", 0.9, "text"));

    var client = openai();
    try {
      var result = client.moderations().create(ModerationCreateParams.builder().model(model).input("a fight").build()).resultsOrThrow().get(0);
      assertThat(result.flaggedOrThrow()).isTrue();
      assertThat(result.categoriesOrThrow().violenceOrThrow()).isTrue();
      assertThat(result.categoryScoresOrThrow().violenceOrThrow()).isEqualTo(0.9);
    } finally {
      client.close();
    }
  }

  @Test
  void toolResultsAreMatched() throws Exception {
    // [CLIENT-27]
    assertServesOnly(mokksy.openai().chat().model(model).toolResultContains("sunny").replyText("ok"), "/v1/chat/completions",
        "{\"model\":\"" + model + "\",\"messages\":[{\"role\":\"tool\",\"tool_call_id\":\"c\",\"content\":\"sunny\"}]}", "sunny", "rainy");
    assertServesOnly(mokksy.anthropic().messages().model(model).toolResultContains("sunny").topK(7).replyText("ok"), "/v1/messages",
        "{\"model\":\"" + model + "\",\"top_k\":7,\"max_tokens\":9,\"messages\":[{\"role\":\"user\",\"content\":"
            + "[{\"type\":\"tool_result\",\"tool_use_id\":\"c\",\"content\":\"sunny\"}]}]}", "sunny", "rainy");
  }

  @Test
  void ollamaOptionsAreMatched() throws Exception {
    // [CLIENT-27]
    assertServesOnly(mokksy.ollama().generate().model(model).systemContains("brief").topP(0.5).topK(40).replyText("ok"), "/api/generate",
        "{\"model\":\"" + model + "\",\"system\":\"be brief\",\"stream\":false,\"options\":{\"top_p\":0.5,\"top_k\":40}}", "40", "41");
    assertServesOnly(mokksy.ollama().embed().model(model).inputContains("hello").replyEmbeddings(new float[] {1f}), "/api/embed",
        "{\"model\":\"" + model + "\",\"input\":\"hello\"}", "hello", "bye");
  }

  @Test
  void rawBodyTextIsMatched() throws Exception {
    // [CLIENT-28]
    assertServesOnly(mokksy.openai().chat().bodyContains(model).replyText("ok"), "/v1/chat/completions",
        "{\"model\":\"" + model + "\",\"messages\":[]}", model, "other");
  }
}
