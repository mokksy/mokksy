package dev.mokksy.client;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.openai.client.okhttp.OpenAIOkHttpClient;
import com.openai.errors.NotFoundException;
import com.openai.models.ChatModel;
import com.openai.models.chat.completions.ChatCompletionCreateParams;
import com.openai.models.responses.ResponseCreateParams;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class JavaClientTest {
  MokksyClient mokksy;

  @BeforeEach
  void start() {
    mokksy = Mokksy.shared().scope();
  }

  @AfterEach
  void stop() {
    try {
      mokksy.verifyNoUnexpectedRequests();
    } finally {
      mokksy.close();
    }
  }

  @Test
  void respondsAndStreamsWithOfficialOpenAiSdk() {
    // [CLIENT-27]
    var model = "gpt-" + UUID.randomUUID();
    mokksy.openai().chat().model(model).userMessageContains("sync").replyText("Hello");
    mokksy.openai().chat().model(model).userMessageContains("stream")
        .replyStream(List.of("a", "b", "c"), r -> r.chunkDelay(Duration.ofMillis(5)));
    var client = OpenAIOkHttpClient.builder().apiKey("x").baseUrl(mokksy.baseUrl() + "/v1").build();

    var sync = client.chat().completions().create(params(model, "sync"));
    assertThat(sync.choicesOrThrow().get(0).messageOrThrow().content()).contains("Hello");

    var sb = new StringBuilder();
    try (var s = client.chat().completions().createStreaming(params(model, "stream"))) {
      s.stream().flatMap(c -> c.choicesOrThrow().stream()).flatMap(c -> c.deltaOrThrow().content().stream()).forEach(sb::append);
    }
    assertThat(sb).hasToString("abc");
  }

  @Test
  void respondsWithToolCallsOnTheResponsesApi() {
    // [CLIENT-24, SRV-79]
    var model = "gpt-" + UUID.randomUUID();
    mokksy.openai().responses().model(model).reply(r -> r.toolCall("get_weather", Map.of("city", "Tallinn")));
    mokksy.openai().responses().model(model).replyStream(List.of("a", "b"), r -> r.chunkDelay(Duration.ofMillis(5)));
    var client = OpenAIOkHttpClient.builder().apiKey("x").baseUrl(mokksy.baseUrl() + "/v1").build();
    var params = ResponseCreateParams.builder().model(model).input("hi").build();

    var response = client.responses().create(params);
    assertThat(response.outputOrThrow().get(0).asFunctionCall().nameOrThrow()).isEqualTo("get_weather");

    var sb = new StringBuilder();
    try (var s = client.responses().createStreaming(params)) {
      s.stream().flatMap(e -> e.outputTextDelta().stream()).forEach(d -> sb.append(d.deltaOrThrow()));
    }
    assertThat(sb).hasToString("ab");
  }

  @Test
  void unmatchedStubIsReported() throws Exception {
    // [CLIENT-41]
    // own server: the check covers every stub registered on it
    try (var isolated = Mokksy.start()) {
      isolated.register("{\"path\":\"/ping\",\"reply\":{\"kind\":\"raw\"}}");
      assertThatThrownBy(isolated::verifyNoUnmatchedStubs)
          .isInstanceOf(AssertionError.class)
          .hasMessageContaining("/ping");

      HttpClient.newHttpClient().send(
          HttpRequest.newBuilder(URI.create(isolated.baseUrl() + "/ping")).build(),
          HttpResponse.BodyHandlers.discarding());
      isolated.verifyNoUnmatchedStubs();
    }
  }

  @Test
  void unmatchedRequestIsJournaledUntilReset() throws Exception {
    // [CLIENT-40, CLIENT-42, CLIENT-35]
    // own server: reset() and the check cover everything registered on it
    try (var isolated = Mokksy.start()) {
      var client = OpenAIOkHttpClient.builder().apiKey("x").baseUrl(isolated.baseUrl() + "/v1").maxRetries(0).build();
      var model = "nobody-registered-" + UUID.randomUUID();
      assertThatThrownBy(() -> client.chat().completions().create(params(model, "x")))
          .isInstanceOf(NotFoundException.class);

      var journal = isolated.unmatchedRequests();
      assertThat(journal).hasSize(1);
      assertThat(journal.get(0).body("/model")).isEqualTo(model);

      isolated.reset();
      isolated.verifyNoUnexpectedRequests();
    }
  }

  @Test
  void agentCardDelayAppliesToTheReply() throws Exception {
    // [CLIENT-25, CLIENT-124]
    var prefix = "/card-" + UUID.randomUUID();
    mokksy.agentCard(prefix, Map.of(), Duration.ofMillis(200));
    var request = HttpRequest.newBuilder(
        URI.create(mokksy.baseUrl() + prefix + "/.well-known/agent-card.json")).build();

    var start = System.nanoTime();
    var response = HttpClient.newHttpClient()
        .send(request, HttpResponse.BodyHandlers.ofString());

    assertThat(response.body()).isEqualTo("{}");
    assertThat(Duration.ofNanos(System.nanoTime() - start)).isGreaterThanOrEqualTo(Duration.ofMillis(200));
  }

  @Test
  void rawStubDefaultsToOkJson() throws Exception {
    // [SRV-73]
    var path = "/raw-" + UUID.randomUUID();
    mokksy.register("{\"method\":\"GET\",\"path\":\"" + path + "\",\"reply\":{\"kind\":\"raw\",\"body\":\"{}\"}}");

    var response = HttpClient.newHttpClient().send(
        HttpRequest.newBuilder(URI.create(mokksy.baseUrl() + path)).build(),
        HttpResponse.BodyHandlers.ofString());

    assertThat(response.statusCode()).isEqualTo(200);
    assertThat(response.headers().firstValue("content-type")).hasValueSatisfying(v -> assertThat(v).startsWith("application/json"));
  }

  @Test
  void rejectsUnknownResponseKind() {
    // [CLIENT-22]
    assertThatThrownBy(() ->
            mokksy.register("{\"path\":\"/x\",\"reply\":{\"kind\":\"nope\"}}"))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("unknown reply.kind");
  }

  private ChatCompletionCreateParams params(String model, String user) {
    return ChatCompletionCreateParams.builder().model(ChatModel.of(model)).addUserMessage(user).build();
  }
}
