package dev.mokksy.docs.mokksy.gemini;

import dev.mokksy.client.Mokksy;
import dev.mokksy.client.MokksyScope;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class GeminiTest {
    private final MokksyScope mokksy = Mokksy.shared().scope();
    private final HttpClient client = HttpClient.newHttpClient();

    @AfterEach
    void afterEach() {
        mokksy.close();
    }

    private String post(String path, String body) throws IOException, InterruptedException {
        var request = HttpRequest.newBuilder(URI.create(mokksy.baseUrl() + path))
            .header("content-type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(body))
            .build();
        return client.send(request, HttpResponse.BodyHandlers.ofString()).body();
    }

    @Test
    void functionResultAndBlockedPrompt() throws Exception {
        // [GEMINI-7, GEMINI-10]
// snips-start: java_gemini_function_result
var model = mokksy.gemini().generateContent().model("gemini-2.0-flash");
model.toolResult("get_weather").replyText("It is sunny.");

var answer = post("/v1/models/gemini-2.0-flash:generateContent",
    "{\"contents\":[{\"parts\":[{\"functionResponse\":{\"name\":\"get_weather\",\"response\":{}}}]}]}");

assertThat(answer).contains("It is sunny.");
// snips-end: java_gemini_function_result

// snips-start: java_gemini_blocked
mokksy.gemini().generateContent().model("gemini-2.5-pro").reply(r -> r.blockReason("SAFETY"));

var blocked = post("/v1/models/gemini-2.5-pro:generateContent", "{}");

assertThat(blocked).contains("\"blockReason\":\"SAFETY\"").doesNotContain("candidates");
// snips-end: java_gemini_blocked
    }

    @Test
    void embeddingsOnVertexAi() throws Exception {
        // [GEMINI-2, GEMINI-9, GEMINI-11]
// snips-start: java_gemini_embeddings
mokksy.gemini().vertex("my-project", "us-central1")
    .embedContent().model("gemini-embedding-001")
    .taskType("RETRIEVAL_QUERY")
    .replyEmbeddings(new float[] {0.25f, 0.5f});

var response = post("/v1beta1/projects/my-project/locations/us-central1/publishers/google"
        + "/models/gemini-embedding-001:embedContent",
    "{\"content\":{},\"embedContentConfig\":{\"taskType\":\"RETRIEVAL_QUERY\"}}");

assertThat(response).contains("\"values\":[0.25,0.5]");
// snips-end: java_gemini_embeddings
    }
}
