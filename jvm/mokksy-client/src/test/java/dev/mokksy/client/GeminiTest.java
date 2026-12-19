package dev.mokksy.client;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.google.genai.Client;
import com.google.genai.errors.ClientException;
import com.google.genai.errors.ServerException;
import com.google.genai.types.FunctionCall;
import com.google.genai.types.GenerateContentResponse;
import com.google.genai.types.HttpOptions;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Drives the stubs with the official Google Gen AI SDK, so the routes are the ones the SDK calls. */
class GeminiTest {
  MokksyServer mokksy;

  @BeforeEach
  void start() {
    mokksy = MokksyServer.shared().scope();
  }

  @AfterEach
  void stop() {
    mokksy.close();
  }

  private Client client(String apiVersion) {
    var options = HttpOptions.builder().baseUrl(mokksy.baseUrl());
    if (apiVersion != null) options.apiVersion(apiVersion);
    return Client.builder().apiKey("dummy").vertexAI(false).httpOptions(options.build()).build();
  }

  private static List<GenerateContentResponse> stream(Client client, String model) {
    var responses = new ArrayList<GenerateContentResponse>();
    try (var stream = client.models.generateContentStream(model, "hi", null)) {
      stream.forEach(responses::add);
    }
    return responses;
  }

  private static List<FunctionCall> functionCalls(List<GenerateContentResponse> responses) {
    return responses.stream().map(GenerateContentResponse::functionCalls).filter(Objects::nonNull)
        .flatMap(List::stream).toList();
  }

  @Test
  void stubsByModelOnV1Routes() {
    // [CLIENT-27, CLIENT-28, CLIENT-29]
    var model = "gemini-" + UUID.randomUUID();
    var text = mokksy.gemini().model(model).userMessageContains("hi").replyText("ahoy");
    var stream = mokksy.gemini().model(model).userMessageContains("hi").replyStream(List.of("he", "llo"));
    var client = client(null);

    var response = client.models.generateContent(model, "hi", null);
    var chunks = stream(client, model).stream().map(r -> Objects.toString(r.text(), "")).toList();

    assertThat(response.text()).isEqualTo("ahoy");
    assertThat(response.modelVersion()).hasValue(model);
    assertThat(String.join("", chunks)).isEqualTo("hello");
    assertThat(text.matchCount()).isEqualTo(1);
    assertThat(stream.matchCount()).isEqualTo(1);
  }

  @Test
  void returnsFunctionCallsInBothReplyTypes() {
    // [CLIENT-29, SRV-78]
    var model = "gemini-" + UUID.randomUUID();
    mokksy.gemini().model(model).toolCall("weather", "{\"city\":\"Tallinn\"}").replyToolCalls();
    mokksy.gemini().model(model).toolCall("weather", "{\"city\":\"Tallinn\"}").replyStream(List.of("checking"));
    var client = client(null);

    var reply = functionCalls(List.of(client.models.generateContent(model, "hi", null)));
    var streamed = functionCalls(stream(client, model));

    for (var calls : List.of(reply, streamed)) {
      assertThat(calls).singleElement().satisfies(call -> {
        assertThat(call.name()).hasValue("weather");
        assertThat(call.args()).hasValue(Map.of("city", "Tallinn"));
      });
    }
  }

  @Test
  void honorsAnExplicitApiVersion() {
    // [CLIENT-27, CLIENT-29]
    var model = "gemini-" + UUID.randomUUID();
    mokksy.gemini().model(model, "v1beta").replyText("v1beta");

    assertThat(client("v1beta").models.generateContent(model, "hi", null).text()).isEqualTo("v1beta");
    assertThatThrownBy(() -> client(null).models.generateContent(model, "hi", null))
        .isInstanceOf(ClientException.class);
    mokksy.reset();
  }

  @Test
  void keepsConcretePaths() {
    // [CLIENT-27, CLIENT-29]
    var model = "gemini-" + UUID.randomUUID();
    mokksy.gemini().generate("/v1/models/" + model + ":generateContent").replyText("explicit");

    assertThat(client(null).models.generateContent(model, "hi", null).text()).isEqualTo("explicit");
  }

  @Test
  void replyErrorWinsAgainstAnEquallySpecificReply() {
    // [CLIENT-36, CLIENT-29, CLIENT-23]
    var model = "gemini-" + UUID.randomUUID();
    mokksy.gemini().model(model).replyText("fine");
    mokksy.gemini().model(model)
        .replyError(500, "{\"error\":{\"code\":500,\"message\":\"boom\",\"status\":\"INTERNAL\"}}", "application/json");

    assertThatThrownBy(() -> client(null).models.generateContent(model, "hi", null))
        .isInstanceOf(ServerException.class)
        .hasMessageContaining("boom");
  }
}
