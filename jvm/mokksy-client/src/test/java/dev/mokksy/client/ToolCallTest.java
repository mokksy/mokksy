package dev.mokksy.client;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.anthropic.client.okhttp.AnthropicOkHttpClient;
import com.anthropic.helpers.MessageAccumulator;
import com.anthropic.models.messages.ContentBlockParam;
import com.anthropic.models.messages.Message;
import com.anthropic.models.messages.MessageCreateParams;
import com.anthropic.models.messages.StopReason;
import com.anthropic.models.messages.ToolResultBlockParam;
import com.openai.client.okhttp.OpenAIOkHttpClient;
import com.openai.errors.BadRequestException;
import com.openai.helpers.ChatCompletionAccumulator;
import com.openai.models.chat.completions.ChatCompletion;
import com.openai.models.chat.completions.ChatCompletionCreateParams;
import com.openai.models.chat.completions.ChatCompletionToolMessageParam;
import com.openai.models.responses.ResponseCreateParams;
import com.openai.models.responses.ResponseInputItem;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Two-turn agent loops: the model asks for a tool, then answers once it sees the result. */
class ToolCallTest {
  static final Map<String, Object> ARGUMENTS = Map.of("city", "Tallinn");
  MokksyClient mokksy;

  @BeforeEach
  void start() {
    mokksy = Mokksy.shared().scope();
  }

  @AfterEach
  void stop() {
    mokksy.close();
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void openAiAgentLoop(boolean streaming) {
    // [CLIENT-24, CLIENT-67]
    var model = "gpt-" + UUID.randomUUID();
    var ask = mokksy.openai().chat().model(model);
    if (streaming) ask.replyStream(List.of(), r -> r.toolCall("get_weather", ARGUMENTS));
    else ask.reply(r -> r.toolCall("get_weather", ARGUMENTS));
    mokksy.openai().chat().model(model).toolResultContains("sunny").replyText("It is sunny");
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
    assertThat(call.functionOrThrow().argumentsOrThrow()).isEqualTo(new com.google.gson.Gson().toJson(ARGUMENTS));

    var second = client.chat().completions().create(params
        .addMessage(choice.messageOrThrow())
        .addMessage(ChatCompletionToolMessageParam.builder().toolCallId(call.idOrThrow()).content("sunny").build())
        .build());
    assertThat(second.choicesOrThrow().get(0).messageOrThrow().content()).contains("It is sunny");
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void anthropicAgentLoop(boolean streaming) {
    // [CLIENT-24, CLIENT-67]
    var model = "claude-" + UUID.randomUUID();
    var ask = mokksy.anthropic().messages().model(model);
    if (streaming) ask.replyStream(List.of("Checking"), r -> r.toolCall("get_weather", ARGUMENTS));
    else ask.reply(r -> r.toolCall("get_weather", ARGUMENTS));
    mokksy.anthropic().messages().model(model).toolResultContains("sunny").replyText("It is sunny");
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

  @Test
  void matchesToolResultsOfResponses() {
    // [CLIENT-67]
    var model = "gpt-" + UUID.randomUUID();
    mokksy.openai().responses().model(model).toolResultContains("sunny").replyText("It is sunny");
    var client = OpenAIOkHttpClient.builder().apiKey("x").baseUrl(mokksy.baseUrl() + "/v1").build();
    var result = ResponseInputItem.FunctionCallOutput.builder().callId("c1").output("sunny").build();

    var response = client.responses().create(ResponseCreateParams.builder().model(model)
        .inputOfResponse(List.of(ResponseInputItem.ofFunctionCallOutput(result))).build());

    var text = response.outputOrThrow().get(0).asMessage().contentOrThrow().get(0).asOutputText().textOrThrow();
    assertThat(text).isEqualTo("It is sunny");
  }

  @Test
  void responsesErrorWinsAgainstAnEquallySpecificReply() {
    // [CLIENT-36]
    var model = "gpt-" + UUID.randomUUID();
    mokksy.openai().responses().model(model).replyText("fine");
    mokksy.openai().responses().model(model).replyError(400, "bad");
    var client = OpenAIOkHttpClient.builder().apiKey("x").maxRetries(0).baseUrl(mokksy.baseUrl() + "/v1").build();
    var params = ResponseCreateParams.builder().model(model).input("hi").build();

    assertThatThrownBy(() -> client.responses().create(params)).isInstanceOf(BadRequestException.class);
  }

  // this module has no Ollama SDK; the TypeScript examples cover its wire format with one
  @Test
  void matchesToolResultsOfOllama() {
    // [CLIENT-67]
    var model = "llama-" + UUID.randomUUID();
    var stub = mokksy.ollama().chat().model(model).toolResult("get_weather").toolResultContains("sunny")
        .replyText("ok");

    post("/api/chat", "{\"model\":\"" + model
        + "\",\"stream\":false,\"messages\":[{\"role\":\"tool\",\"tool_name\":\"get_weather\",\"content\":\"sunny\"}]}");

    assertThat(stub.matchCount()).isEqualTo(1);
  }

  private void post(String path, String body) {
    try {
      var request = HttpRequest.newBuilder(URI.create(mokksy.baseUrl() + path))
          .header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString(body)).build();
      HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.ofString());
    } catch (IOException | InterruptedException e) {
      throw new IllegalStateException(e);
    }
  }
}
