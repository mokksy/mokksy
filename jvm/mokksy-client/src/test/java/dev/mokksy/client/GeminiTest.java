package dev.mokksy.client;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.google.auth.oauth2.AccessToken;
import com.google.auth.oauth2.GoogleCredentials;
import com.google.genai.Client;
import com.google.genai.errors.ClientException;
import com.google.genai.errors.ServerException;
import com.google.genai.types.Content;
import com.google.genai.types.EmbedContentConfig;
import com.google.genai.types.FunctionCall;
import com.google.genai.types.GenerateContentResponse;
import com.google.genai.types.HttpOptions;
import com.google.genai.types.Part;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** Drives the stubs with the official Google Gen AI SDK, so the routes are the ones the SDK calls. */
class GeminiTest {
  MokksyClient mokksy;

  @BeforeEach
  void start() {
    mokksy = Mokksy.shared().scope();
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
    // [CLIENT-27, CLIENT-28, GEMINI-1]
    var model = "gemini-" + UUID.randomUUID();
    var text = mokksy.gemini().generateContent().model(model).userMessageContains("hi").replyText("ahoy");
    var stream = mokksy.gemini().generateContent().model(model).userMessageContains("hi").replyStream(List.of("he", "llo"));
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
    // [GEMINI-1, GEMINI-4]
    var model = "gemini-" + UUID.randomUUID();
    mokksy.gemini().generateContent().model(model).reply(r -> r.toolCall("weather", Map.of("city", "Tallinn")));
    mokksy.gemini().generateContent().model(model)
        .replyStream(List.of("checking"), r -> r.toolCall("weather", Map.of("city", "Tallinn")));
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
    // [CLIENT-27, GEMINI-1]
    var model = "gemini-" + UUID.randomUUID();
    mokksy.gemini().generateContent("v1beta").model(model).replyText("v1beta");

    assertThat(client("v1beta").models.generateContent(model, "hi", null).text()).isEqualTo("v1beta");
    assertThatThrownBy(() -> client(null).models.generateContent(model, "hi", null))
        .isInstanceOf(ClientException.class);
    mokksy.reset();
  }

  @Test
  void withoutAModelAStubAnswersEveryModel() {
    // [CLIENT-27, GEMINI-1]
    mokksy.gemini().generateContent().replyText("any");

    assertThat(client(null).models.generateContent("gemini-" + UUID.randomUUID(), "hi", null).text()).isEqualTo("any");
  }

  @Test
  void aBlockedPromptTakesNoContent() {
    // [GEMINI-10]
    var stub = mokksy.gemini().generateContent();

    assertThatThrownBy(() -> stub.reply(r -> r.blockReason("SAFETY").text("x")))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> stub.replyStream(List.of("x"), r -> r.blockReason("SAFETY")))
        .isInstanceOf(IllegalArgumentException.class);
    var count = mokksy.gemini().countTokens();
    assertThatThrownBy(() -> count.reply(-1)).isInstanceOf(IllegalArgumentException.class);
    stub.replyText("ok");
    count.reply(1);
    mokksy.reset();
  }

  @Test
  void replyErrorWinsAgainstAnEquallySpecificReply() {
    // [CLIENT-36, GEMINI-1, CLIENT-23]
    var model = "gemini-" + UUID.randomUUID();
    mokksy.gemini().generateContent().model(model).replyText("fine");
    mokksy.gemini().generateContent().model(model).replyError(500, "boom");

    assertThatThrownBy(() -> client(null).models.generateContent(model, "hi", null))
        .isInstanceOf(ServerException.class)
        .hasMessageContaining("boom");
    assertThatThrownBy(() -> client(null).models.generateContentStream(model, "hi", null))
        .isInstanceOf(ServerException.class)
        .hasMessageContaining("boom");
  }

  @Test
  void answersVertexAiCallsOfTheSdk() {
    // [GEMINI-1, GEMINI-10, GEMINI-2]
    var model = "gemini-" + UUID.randomUUID();
    var vertex = mokksy.gemini().vertex("p", "l");
    vertex.generateContent().model(model).replyText("ahoy");
    vertex.countTokens().model(model).reply(12, 4);
    var client = vertexClient();

    var reply = client.models.generateContent(model, "hi", null);
    var count = client.models.countTokens(model, "hi", null);

    assertThat(reply.text()).isEqualTo("ahoy");
    assertThat(count.totalTokens()).hasValue(12);
  }

  @Test
  void routesFunctionResultsAndRepliesWithUsageSafetyAndParts() {
    // [GEMINI-10, GEMINI-6, GEMINI-8]
    var model = "gemini-" + UUID.randomUUID();
    var stub = mokksy.gemini().generateContent().model(model)
        .toolResult("weather")
        .toolResultContains("sunny")
        .reply(r -> r.usage(Map.of("thoughtsTokenCount", 7))
            .safetyRating("HARM_CATEGORY_HARASSMENT", "HIGH")
            .part(Map.of("text", "sunny")));
    var result = Content.builder().role("user")
        .parts(Part.fromFunctionResponse("weather", Map.of("sky", "sunny"))).build();

    var response = client(null).models.generateContent(model, result, null);

    assertThat(response.text()).isEqualTo("sunny");
    assertThat(response.usageMetadata().flatMap(u -> u.thoughtsTokenCount())).hasValue(7);
    assertThat(response.candidates().orElseThrow().get(0).safetyRatings()).isPresent();
    assertThat(stub.matchCount()).isEqualTo(1);
  }

  @Test
  void blocksPromptsInBothReplyTypes() {
    // [GEMINI-10, GEMINI-7, CLIENT-120]
    var model = "gemini-" + UUID.randomUUID();
    mokksy.gemini().generateContent().model(model).reply(r -> r.blockReason("SAFETY"));
    mokksy.gemini().generateContent().model(model).replyStream(List.of(), r -> r.blockReason("SAFETY"));
    var client = client(null);

    var responses = new ArrayList<>(stream(client, model));
    responses.add(client.models.generateContent(model, "hi", null));

    assertThat(responses).hasSize(2).allSatisfy(r -> {
      assertThat(r.candidates()).isEmpty();
      assertThat(r.promptFeedback().flatMap(f -> f.blockReason())).isPresent();
    });
  }

  @ParameterizedTest
  @CsvSource({"false, 1", "false, 2", "true, 1", "true, 2"})
  void embedsContentOnBothVariants(boolean vertexAi, int inputs) {
    // [GEMINI-11, GEMINI-9, GEMINI-2]
    var model = "gemini-embedding-001-" + UUID.randomUUID();
    var group = vertexAi ? mokksy.gemini().vertex("p", "l") : mokksy.gemini();
    var vectors = new float[inputs][];
    for (int i = 0; i < inputs; i++) vectors[i] = new float[] {i, 0.5f};
    group.embedContent().model(model).taskType("RETRIEVAL_QUERY").outputDimensionality(2).inputContains("first")
        .replyEmbeddings(vectors[0], Arrays.copyOfRange(vectors, 1, vectors.length));
    var config = EmbedContentConfig.builder().taskType("RETRIEVAL_QUERY").outputDimensionality(2).build();

    var response = (vertexAi ? vertexClient() : client(null)).models
        .embedContent(model, List.of("first", "second").subList(0, inputs), config);

    assertThat(response.embeddings().orElseThrow()).hasSize(inputs);
  }

  @ParameterizedTest
  @CsvSource({"false", "true"})
  void anEmbedErrorBeatsAReplyWithTheSameFilters(boolean vertexAi) {
    // [GEMINI-11]
    var model = "gemini-embedding-001-" + UUID.randomUUID();
    var group = vertexAi ? mokksy.gemini().vertex("p", "l") : mokksy.gemini();
    group.embedContent().model(model).taskType("RETRIEVAL_QUERY").replyEmbeddings(new float[] {1});
    group.embedContent().model(model).taskType("RETRIEVAL_QUERY")
        .replyError(400, "nope");
    var config = EmbedContentConfig.builder().taskType("RETRIEVAL_QUERY").build();
    var client = vertexAi ? vertexClient() : client(null);

    assertThatThrownBy(() -> client.models.embedContent(model, "hi", config)).isInstanceOf(ClientException.class);
  }

  @Test
  void embedInputContainsReadsOnlyTheInputText() {
    // [GEMINI-11]
    var model = "gemini-embedding-001-" + UUID.randomUUID();
    mokksy.gemini().embedContent().model(model).inputContains("user").replyEmbeddings(new float[] {1});
    var client = client(null);

    // the SDK sends `role: "user"` with every input
    assertThatThrownBy(() -> client.models.embedContent(model, "hello", null)).isInstanceOf(ClientException.class);
    assertThat(client.models.embedContent(model, "a user", null).embeddings().orElseThrow()).hasSize(1);
  }

  @Test
  void oneEmbedStubAnswersEveryRoute() throws Exception {
    // [GEMINI-11]
    var model = "gemini-embedding-2.0-" + UUID.randomUUID();
    var stub = mokksy.gemini().embedContent().model(model).replyEmbeddings(new float[] {1});
    var http = HttpClient.newHttpClient();

    for (var action : List.of("embedContent", "batchEmbedContents", "predict")) {
      var request = HttpRequest.newBuilder(URI.create(mokksy.baseUrl() + "/v1/models/" + model + ":" + action))
          .POST(HttpRequest.BodyPublishers.ofString("{}")).build();
      assertThat(http.send(request, HttpResponse.BodyHandlers.discarding()).statusCode()).isEqualTo(200);
    }
    assertThat(stub.matchCount()).isEqualTo(3);
  }

  @Test
  void aTextEmbeddingModelCallsPredictOnVertexAi() {
    // [GEMINI-11, GEMINI-9, GEMINI-2]
    var model = "text-embedding-005-" + UUID.randomUUID();
    mokksy.gemini().vertex("p", "l").embedContent().model(model).taskType("RETRIEVAL_QUERY")
        .replyEmbeddings(new float[] {0}, new float[] {1});
    var config = EmbedContentConfig.builder().taskType("RETRIEVAL_QUERY").build();

    var response = vertexClient().models.embedContent(model, List.of("first", "second"), config);

    assertThat(response.embeddings().orElseThrow()).hasSize(2);
  }

  private Client vertexClient() {
    var credentials = GoogleCredentials.create(AccessToken.newBuilder().setTokenValue("dummy").build());
    return Client.builder().vertexAI(true).project("p").location("l").credentials(credentials)
        .httpOptions(HttpOptions.builder().baseUrl(mokksy.baseUrl()).build()).build();
  }
}
