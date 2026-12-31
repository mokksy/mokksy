package dev.mokksy.docs.ai;

import com.google.auth.oauth2.AccessToken;
import com.google.auth.oauth2.GoogleCredentials;
import com.google.genai.Client;
import com.google.genai.types.HttpOptions;
import dev.langchain4j.model.googleai.GoogleAiGeminiChatModel;
import dev.mokksy.client.Mokksy;
import dev.mokksy.client.MokksyScope;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class GeminiExamplesTest {
    private final MokksyScope mokksy = Mokksy.shared().scope();

    @AfterEach
    void afterEach() {
        mokksy.close();
    }

    private Client vertexClient() {
// snips-start: java_gemini_vertex_client
var client = Client.builder()
    .project("my-project")
    .location("us-central1")
    .credentials(GoogleCredentials.create(AccessToken.newBuilder().setTokenValue("dummy-token").build()))
    .vertexAI(true)
    .httpOptions(HttpOptions.builder().baseUrl(mokksy.baseUrl()).build())
    .build();
// snips-end: java_gemini_vertex_client
        return client;
    }

    @Test
    void vertex() {
        // [GEMINI-2, GEMINI-3]
        try (var client = vertexClient()) {
// snips-start: java_gemini_vertex
mokksy.gemini().vertex("my-project", "us-central1").generateContent().model("gemini-2.0-flash")
    .userMessageContains("say 'Hello!'")
    .replyText("Hello!");

var response = client.models.generateContent("gemini-2.0-flash", "Just say 'Hello!'", null);
System.out.println(response.text()); // Hello!
// snips-end: java_gemini_vertex
            assertThat(response.text()).isEqualTo("Hello!");
        }
    }

    @Test
    void streaming() {
        // [GEMINI-2, GEMINI-3]
        try (var client = vertexClient()) {
// snips-start: java_gemini_stream
mokksy.gemini().vertex("my-project", "us-central1").generateContent().model("gemini-2.0-flash")
    .userMessageContains("count")
    .replyStream(List.of("One", ", two", ", three"), r -> r.chunkDelay(Duration.ofMillis(50)));

try (var stream = client.models.generateContentStream("gemini-2.0-flash", "count to three", null)) {
    stream.forEach(chunk -> System.out.print(chunk.text()));
}
// snips-end: java_gemini_stream
        }
    }

    @Test
    void apiKey() {
        // [GEMINI-1, GEMINI-3]
// snips-start: java_gemini_api_key
var client = Client.builder()
    .apiKey("test-key")
    .httpOptions(HttpOptions.builder().baseUrl(mokksy.baseUrl()).build())
    .build();

mokksy.gemini().generateContent().model("gemini-2.0-flash").userMessageContains("say hello").replyText("Hello!");

var response = client.models.generateContent("gemini-2.0-flash", "Just say hello", null);
System.out.println(response.text()); // Hello!
// snips-end: java_gemini_api_key
        assertThat(response.text()).isEqualTo("Hello!");
        client.close();
    }

    @Test
    void apiVersion() {
        // [GEMINI-1]
// snips-start: java_gemini_api_version
mokksy.gemini().generateContent("v1beta").model("gemini-2.0-flash").replyText("Hello!");
// snips-end: java_gemini_api_version
    }

    @Test
    void langChain4j() {
        // [GEMINI-3]
// snips-start: java_gemini_langchain4j
mokksy.gemini().generateContent("v1beta").model("gemini-2.5-flash").replyText("Hello");

var model = GoogleAiGeminiChatModel.builder()
    .baseUrl(mokksy.baseUrl() + "/v1beta")
    .apiKey("test-key")
    .modelName("gemini-2.5-flash")
    .build();

System.out.println(model.chat("Hi")); // Hello
// snips-end: java_gemini_langchain4j
        assertThat(model.chat("Hi")).isEqualTo("Hello");
    }
}
