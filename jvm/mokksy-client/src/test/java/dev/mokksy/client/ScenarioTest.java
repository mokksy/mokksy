package dev.mokksy.client;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.google.gson.JsonParser;
import com.openai.client.okhttp.OpenAIOkHttpClient;
import com.openai.errors.RateLimitException;
import com.openai.models.chat.completions.ChatCompletionCreateParams;
import com.openai.models.chat.completions.ChatCompletionMessage;
import java.time.Duration;
import java.util.Map;
import org.junit.jupiter.api.Test;

class ScenarioTest {
  @Test
  void rateLimitedOnceThenAnswersAndCallsAToolForAnotherPrompt() {
    // [CLIENT-116]
    try (var mokksy = Mokksy.shared().scope()) {
      var chat = mokksy.openai().chat().model("gpt-4o");
      var tallinn = chat.userMessageContains("Tallinn");
      tallinn.once().replyError(429, "Slow down", e -> e.retryAfter(Duration.ofSeconds(1)));
      var answer = tallinn.replyText("Snowy");
      chat.userMessageContains("weather").reply(r -> r.toolCall("get_weather", Map.of("city", "Tallinn")));
      var openai = OpenAIOkHttpClient.builder().apiKey("x").baseUrl(mokksy.baseUrl() + "/v1").maxRetries(0).build();

      assertThatThrownBy(() -> ask(openai, "How is Tallinn?")).isInstanceOfSatisfying(RateLimitException.class, e -> {
        assertThat(e).hasMessage("429: Slow down");
        assertThat(e.headers().orElseThrow().values("retry-after")).containsExactly("1");
      });
      assertThat(ask(openai, "How is Tallinn?").content()).contains("Snowy");
      var call = ask(openai, "What is the weather?").toolCallsOrThrow().get(0).asFunction().functionOrThrow();
      assertThat(call.nameOrThrow()).isEqualTo("get_weather");
      assertThat(JsonParser.parseString(call.argumentsOrThrow().toString()))
          .isEqualTo(JsonParser.parseString("{\"city\":\"Tallinn\"}"));
      answer.verify(1);
    }
  }

  private static ChatCompletionMessage ask(com.openai.client.OpenAIClient openai, String content) {
    var params = ChatCompletionCreateParams.builder().model("gpt-4o").addUserMessage(content).build();
    return openai.chat().completions().create(params).choicesOrThrow().get(0).messageOrThrow();
  }
}
