package dev.mokksy.client;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/** The same calls on the chat builder of every provider; the provider tests cover the replies with the official SDKs. */
class ChatApiTest {
  static final HttpClient http = HttpClient.newHttpClient();
  MokksyClient mokksy;

  enum Provider {
    OPENAI_CHAT(m -> m.openai().chat().temperature(0.5).topP(0.9), "/v1/chat/completions", """
        {"temperature":0.5,"top_p":0.8999999761581421,"max_completion_tokens":7,"messages":[{"role":"system","content":"Be brief"},
         {"role":"user","content":"weather?"},{"role":"tool","tool_call_id":"c","content":"sunny"}]}"""),
    OPENAI_RESPONSES(m -> m.openai().responses().temperature(0.5).topP(0.9), "/v1/responses", """
        {"temperature":0.5,"top_p":0.8999999761581421,"max_output_tokens":7,"instructions":"Be brief",
         "input":[{"role":"user","content":"weather?"},{"type":"function_call_output","call_id":"c","output":"sunny"}]}"""),
    ANTHROPIC(m -> m.anthropic().messages().temperature(0.5).topP(0.9), "/v1/messages", """
        {"temperature":0.5,"top_p":0.8999999761581421,"max_tokens":7,"system":"Be brief","messages":[{"role":"user","content":"weather?"},
         {"role":"user","content":[{"type":"tool_result","tool_use_id":"c","content":"sunny"}]}]}"""),
    GEMINI(m -> m.gemini().generateContent().model("m").temperature(0.5).topP(0.9), "/v1/models/m:generateContent", """
        {"generationConfig":{"temperature":0.5,"topP":0.8999999761581421,"maxOutputTokens":7},"systemInstruction":{"parts":[{"text":"Be brief"}]},
         "contents":[{"role":"user","parts":[{"text":"weather?"},
          {"functionResponse":{"name":"f","response":{"sky":"sunny"}}}]}]}"""),
    OLLAMA(m -> m.ollama().chat().temperature(0.5).topP(0.9), "/api/chat", """
        {"stream":false,"options":{"temperature":0.5,"top_p":0.8999999761581421,"num_predict":7},"messages":[{"role":"system","content":"Be brief"},
         {"role":"user","content":"weather?"},{"role":"tool","content":"sunny"}]}""");

    final Function<MokksyClient, ChatApi<?, ?, ?, ?>> chat;
    final String path;
    final String request;

    Provider(Function<MokksyClient, ChatApi<?, ?, ?, ?>> chat, String path, String request) {
      this.chat = chat;
      this.path = path;
      this.request = request;
    }
  }

  @BeforeEach
  void start() {
    mokksy = Mokksy.shared().scope();
  }

  @AfterEach
  void stop() {
    mokksy.close();
  }

  @ParameterizedTest
  @EnumSource
  void matchesAndRepliesWithToolCalls(Provider provider) throws Exception {
    // [CLIENT-68, CLIENT-24, SRV-85]
    var stub = askForTools(provider.chat.apply(mokksy)
        .maxOutputTokens(7)
        .userMessageContains("weather").systemMessageContains("brief").toolResultContains("sunny"));

    assertThat(post(provider.path, provider.request).body()).contains("get_weather", "Tallinn", "call-1", "get_time");
    // each matcher alone rejects a request that differs in its value
    for (var matched : List.of("0.5", "0.8999999761581421", ":7", "brief", "weather", "sunny")) {
      var other = provider.request.replace(matched, matched.startsWith(":") ? ":8" : "0");
      assertThat(post(provider.path, other).statusCode()).as(matched).isEqualTo(404);
    }
    assertThat(stub.matchCount()).isEqualTo(1);
  }

  private HttpResponse<String> post(String path, String body) throws Exception {
    var request = HttpRequest.newBuilder(URI.create(mokksy.baseUrl() + path))
        .header("content-type", "application/json").POST(HttpRequest.BodyPublishers.ofString(body)).build();
    return http.send(request, HttpResponse.BodyHandlers.ofString());
  }

  @ParameterizedTest
  @EnumSource
  void anEmptyReplyIsRejected(Provider provider) {
    // [CLIENT-109]
    var chat = provider.chat.apply(mokksy);

    assertThatThrownBy(() -> chat.replyStream(null)).isInstanceOf(NullPointerException.class);
    assertThatThrownBy(() -> askForNothing(chat)).isInstanceOf(IllegalArgumentException.class);
    chat.replyText("ok");
  }

  @ParameterizedTest
  @EnumSource
  void errorsTakeRetryAfterAndDelay(Provider provider) throws Exception {
    // [CLIENT-68, CLIENT-106]
    rateLimit(provider.chat.apply(mokksy));

    var reply = post(provider.path, provider.request);

    assertThat(reply.statusCode()).isEqualTo(429);
    assertThat(reply.headers().firstValue("retry-after")).contains("2");
  }

  @SuppressWarnings("unchecked")
  private static <S extends ChatApi<S, R, T, E>, R extends ToolCallReply<R>, T extends ToolCallReply<T>,
      E extends ProviderStub.RetryOptions<E>> void rateLimit(ChatApi<?, ?, ?, ?> chat) {
    ((ChatApi<S, R, T, E>) chat).replyError(429, "Slow down",
        e -> e.retryAfter(Duration.ofMillis(1500)).delay(Duration.ofMillis(5)));
  }

  /** A provider-neutral helper. */
  @SuppressWarnings("unchecked")
  private static <S extends ChatApi<S, R, T, ?>, R extends ToolCallReply<R>, T extends ToolCallReply<T>>
      RegisteredStub askForTools(ChatApi<?, ?, ?, ?> chat) {
    return ((ChatApi<S, R, T, ?>) chat).reply(r -> r
        .toolCall("get_weather", Map.of("city", "Tallinn"), "call-1").toolCall("get_time"));
  }

  @SuppressWarnings("unchecked")
  private static <S extends ChatApi<S, R, T, ?>, R extends ToolCallReply<R>, T extends ToolCallReply<T>>
      void askForNothing(ChatApi<?, ?, ?, ?> chat) {
    ((ChatApi<S, R, T, ?>) chat).reply(r -> {});
  }
}
