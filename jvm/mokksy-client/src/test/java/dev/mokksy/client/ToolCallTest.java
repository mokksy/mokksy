package dev.mokksy.client;

import static org.assertj.core.api.Assertions.assertThat;

import com.anthropic.client.okhttp.AnthropicOkHttpClient;
import com.anthropic.helpers.MessageAccumulator;
import com.anthropic.models.messages.ContentBlockParam;
import com.anthropic.models.messages.Message;
import com.anthropic.models.messages.MessageCreateParams;
import com.anthropic.models.messages.StopReason;
import com.anthropic.models.messages.ToolResultBlockParam;
import com.openai.client.okhttp.OpenAIOkHttpClient;
import com.openai.helpers.ChatCompletionAccumulator;
import com.openai.models.chat.completions.ChatCompletion;
import com.openai.models.chat.completions.ChatCompletionCreateParams;
import com.openai.models.chat.completions.ChatCompletionToolMessageParam;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Two-turn agent loops: the model asks for a tool, then answers once it sees the result. */
class ToolCallTest {
  static final String ARGUMENTS = "{\"city\":\"Tallinn\"}";
  MokksyServer mokksy;

  @BeforeEach
  void start() {
    mokksy = MokksyServer.shared().scope();
  }

  @AfterEach
  void stop() {
    mokksy.close();
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void openAiAgentLoop(boolean streaming) {
    // [CLIENT-24]
    var model = "gpt-" + UUID.randomUUID();
    var ask = mokksy.openai().chat().model(model).toolCall("get_weather", ARGUMENTS);
    if (streaming) ask.replyStream(List.of());
    else ask.replyToolCalls();
    mokksy.openai().chat().model(model).matchContains("/messages/[role=tool]/content", "sunny").replyText("It is sunny");
    var client = OpenAIOkHttpClient.builder().apiKey("x").baseUrl(mokksy.baseUrl() + "/v1").build();
    var params = ChatCompletionCreateParams.builder().model(model).addUserMessage("Weather in Tallinn?");

    ChatCompletion first;
    if (streaming) {
      var accumulator = ChatCompletionAccumulator.create();
      try (var stream = client.chat().completions().createStreaming(params.build())) {
        stream.stream().forEach(accumulator::accumulate);
      }
      first = accumulator.chatCompletion();
    } else {
      first = client.chat().completions().create(params.build());
    }

    var choice = first.choicesOrThrow().get(0);
    assertThat(choice.finishReason()).contains(ChatCompletion.Choice.FinishReason.TOOL_CALLS);
    var call = choice.messageOrThrow().toolCallsOrThrow().get(0).asFunction();
    assertThat(call.functionOrThrow().nameOrThrow()).isEqualTo("get_weather");
    assertThat(call.functionOrThrow().argumentsOrThrow()).isEqualTo(ARGUMENTS);

    var second = client.chat().completions().create(params
        .addMessage(choice.messageOrThrow())
        .addMessage(ChatCompletionToolMessageParam.builder().toolCallId(call.idOrThrow()).content("sunny").build())
        .build());
    assertThat(second.choicesOrThrow().get(0).messageOrThrow().content()).contains("It is sunny");
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void anthropicAgentLoop(boolean streaming) {
    // [CLIENT-24]
    var model = "claude-" + UUID.randomUUID();
    var ask = mokksy.anthropic().messages().model(model).toolCall("get_weather", ARGUMENTS);
    if (streaming) ask.replyStream(List.of("Checking"));
    else ask.replyToolCalls();
    mokksy.anthropic().messages().model(model).bodyContains("tool_result").replyText("It is sunny");
    var client = AnthropicOkHttpClient.builder().apiKey("x").baseUrl(mokksy.baseUrl()).build();
    var params = MessageCreateParams.builder().model(model).maxTokens(100).addUserMessage("Weather in Tallinn?");

    Message first;
    if (streaming) {
      var accumulator = MessageAccumulator.create();
      try (var stream = client.messages().createStreaming(params.build())) {
        stream.stream().forEach(accumulator::accumulate);
      }
      first = accumulator.message();
    } else {
      first = client.messages().create(params.build());
    }

    assertThat(first.stopReason()).contains(StopReason.TOOL_USE);
    var call = first.content().stream().flatMap(b -> b.toolUse().stream()).findFirst().orElseThrow();
    assertThat(call.name()).isEqualTo("get_weather");
    assertThat(call._input().convert(Map.class)).isEqualTo(Map.of("city", "Tallinn"));

    var result = ToolResultBlockParam.builder().toolUseId(call.id()).content("sunny").build();
    var second = client.messages().create(params
        .addMessage(first)
        .addUserMessageOfContentBlockParams(List.of(ContentBlockParam.ofToolResult(result)))
        .build());
    assertThat(second.content().get(0).text().orElseThrow().text()).isEqualTo("It is sunny");
  }
}
