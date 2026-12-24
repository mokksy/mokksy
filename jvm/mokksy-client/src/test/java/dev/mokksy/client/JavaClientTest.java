package dev.mokksy.client;

import static org.assertj.core.api.Assertions.assertThat;

import com.openai.client.okhttp.OpenAIOkHttpClient;
import com.openai.models.ChatModel;
import com.openai.models.chat.completions.ChatCompletionCreateParams;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class JavaClientTest {
  MokksyServer mokksy;

  @BeforeEach
  void start() {
    mokksy = MokksyServer.shared().scope();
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
        .delayBetweenChunks(Duration.ofMillis(5)).replyStream(List.of("a", "b", "c"));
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
    mokksy.openai().responses().model(model).toolCall("get_weather", "{\"city\":\"Tallinn\"}").replyToolCalls();
    mokksy.openai().responses().model(model).delayBetweenChunks(Duration.ofMillis(5)).replyStream(List.of("a", "b"));
    var client = OpenAIOkHttpClient.builder().apiKey("x").baseUrl(mokksy.baseUrl() + "/v1").build();
    var params = com.openai.models.responses.ResponseCreateParams.builder().model(model).input("hi").build();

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
    try (var isolated = MokksyServer.start()) {
      isolated.register("{\"path\":\"/ping\",\"respond\":{\"kind\":\"raw\"}}");
      org.assertj.core.api.Assertions.assertThatThrownBy(isolated::verifyNoUnmatchedStubs)
          .isInstanceOf(AssertionError.class)
          .hasMessageContaining("/ping");

      java.net.http.HttpClient.newHttpClient().send(
          java.net.http.HttpRequest.newBuilder(java.net.URI.create(isolated.baseUrl() + "/ping")).build(),
          java.net.http.HttpResponse.BodyHandlers.discarding());
      isolated.verifyNoUnmatchedStubs();
    }
  }

  @Test
  void unmatchedRequestIsJournaledUntilReset() throws Exception {
    // [CLIENT-40, CLIENT-42]
    // own server: reset() and the check cover everything registered on it
    try (var isolated = MokksyServer.start()) {
      var client = OpenAIOkHttpClient.builder().apiKey("x").baseUrl(isolated.baseUrl() + "/v1").maxRetries(0).build();
      var model = "nobody-registered-" + UUID.randomUUID();
      org.assertj.core.api.Assertions.assertThatThrownBy(() -> client.chat().completions().create(params(model, "x")))
          .isInstanceOf(com.openai.errors.NotFoundException.class);

      var journal = new com.fasterxml.jackson.databind.ObjectMapper().readTree(isolated.unmatchedRequests());
      assertThat(journal).hasSize(1);
      var body = journal.get(0).at("/body");
      if (body.isTextual()) body = new com.fasterxml.jackson.databind.ObjectMapper().readTree(body.asText());
      assertThat(body.at("/model").asText()).isEqualTo(model);

      isolated.reset();
      isolated.verifyNoUnexpectedRequests();
    }
  }

  @Test
  void agentCardDelayAppliesToTheReply() throws Exception {
    // [CLIENT-25]
    var prefix = "/card-" + UUID.randomUUID();
    mokksy.agentCard(prefix, "{}", Duration.ofMillis(200));
    var request = java.net.http.HttpRequest.newBuilder(
        java.net.URI.create(mokksy.baseUrl() + prefix + "/.well-known/agent-card.json")).build();

    var start = System.nanoTime();
    var response = java.net.http.HttpClient.newHttpClient()
        .send(request, java.net.http.HttpResponse.BodyHandlers.ofString());

    assertThat(response.body()).isEqualTo("{}");
    assertThat(Duration.ofNanos(System.nanoTime() - start)).isGreaterThanOrEqualTo(Duration.ofMillis(200));
  }

  @Test
  void rawStubDefaultsToOkJson() throws Exception {
    // [SRV-73]
    var path = "/raw-" + UUID.randomUUID();
    mokksy.register("{\"method\":\"GET\",\"path\":\"" + path + "\",\"respond\":{\"kind\":\"raw\",\"body\":\"{}\"}}");

    var response = java.net.http.HttpClient.newHttpClient().send(
        java.net.http.HttpRequest.newBuilder(java.net.URI.create(mokksy.baseUrl() + path)).build(),
        java.net.http.HttpResponse.BodyHandlers.ofString());

    assertThat(response.statusCode()).isEqualTo(200);
    assertThat(response.headers().firstValue("content-type")).hasValueSatisfying(v -> assertThat(v).startsWith("application/json"));
  }

  @Test
  void rejectsUnknownResponseKind() {
    // [CLIENT-22]
    org.assertj.core.api.Assertions.assertThatThrownBy(() ->
            mokksy.register("{\"path\":\"/x\",\"respond\":{\"kind\":\"nope\"}}"))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("unknown respond.kind");
  }

  private ChatCompletionCreateParams params(String model, String user) {
    return ChatCompletionCreateParams.builder().model(ChatModel.of(model)).addUserMessage(user).build();
  }
}
