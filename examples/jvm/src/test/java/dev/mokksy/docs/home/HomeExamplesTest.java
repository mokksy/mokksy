package dev.mokksy.docs.home;

import java.util.Map;
import com.openai.client.okhttp.OpenAIOkHttpClient;
import com.openai.models.chat.completions.ChatCompletionCreateParams;
import dev.mokksy.client.HttpStub;
import dev.mokksy.client.Mokksy;
import dev.mokksy.client.MokksyClient;
import dev.mokksy.client.StreamScript;
import dev.mokksy.client.StreamStub;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class HomeExamplesTest {
    @Test
    void simplePost() throws Exception {
        // [SRV-73]
// snips-start: java_home_simple_post
try (var mokksy = Mokksy.start()) {
    mokksy.post("/items")
        .bodyContains("widget")
        .replyJson(Map.of("id", "42"), r -> r.status(201).header("Location", "/items/42"));

    var request = HttpRequest.newBuilder(URI.create(mokksy.baseUrl() + "/items"))
        .header("Content-Type", "application/json")
        .POST(HttpRequest.BodyPublishers.ofString("{\"name\":\"widget\"}"))
        .build();
    var reply = HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.ofString());
    System.out.println(reply.body()); // {"id":"42"}
}
// snips-end: java_home_simple_post
    }

    @Test
    void streamingResponse() throws Exception {
        // [SRV-75, SRV-76]
// snips-start: java_home_streaming_response
try (var mokksy = Mokksy.start()) {
    mokksy.stream("/stream")
        .framing(StreamStub.Framing.RAW)
        .replyScript(new StreamScript()
            .send("Hello")
            .send(" World", Duration.ofMillis(50)));

    var request = HttpRequest.newBuilder(URI.create(mokksy.baseUrl() + "/stream"))
        .POST(HttpRequest.BodyPublishers.noBody()).build();
    var reply = HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.ofString());
    System.out.println(reply.body()); // Hello World
}
// snips-end: java_home_streaming_response
    }

    @Test
    void multipartUpload() throws Exception {
        // [CLIENT-20]
// snips-start: java_home_multipart_file_upload
try (var mokksy = Mokksy.start()) {
    mokksy.post("/upload")
        .body("/description", "Mokksy upload")
        .body("/avatar/filename", "photo.bin")
        .replyText("file-upload-ok");

    var boundary = "mokksy-upload";
    var form = String.join("\r\n",
        "--" + boundary,
        "Content-Disposition: form-data; name=\"description\"", "", "Mokksy upload",
        "--" + boundary,
        "Content-Disposition: form-data; name=\"avatar\"; filename=\"photo.bin\"",
        "Content-Type: application/octet-stream", "", "expected",
        "--" + boundary + "--", "");
    var request = HttpRequest.newBuilder(URI.create(mokksy.baseUrl() + "/upload"))
        .header("Content-Type", "multipart/form-data; boundary=" + boundary)
        .POST(HttpRequest.BodyPublishers.ofString(form))
        .build();
    var response = HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.ofString());
    System.out.println(response.body()); // file-upload-ok
}
// snips-end: java_home_multipart_file_upload
    }

    @Test
    void failure() throws Exception {
        // [SRV-72, SRV-73]
// snips-start: java_home_failure_simulation
try (var mokksy = Mokksy.start()) {
    mokksy.post("/payments")
        .replyJson(Map.of("error", "rate_limited"), r -> r.status(429).header("Retry-After", "30"));

    var request = HttpRequest.newBuilder(URI.create(mokksy.baseUrl() + "/payments"))
        .POST(HttpRequest.BodyPublishers.noBody()).build();
    var reply = HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.ofString());
    System.out.println(reply.statusCode()); // 429
}
// snips-end: java_home_failure_simulation
    }

    @Test
    void openAiChat() {
        // [SRV-80]
// snips-start: java_home_openai_chat_completion
// The suite shares the server. Closing this scope removes only this test’s stubs.
try (var mokksy = Mokksy.shared().scope()) {
    // Stub a chat completion
    mokksy.openai().chat()
        .model("gpt-6-luna")
        .userMessageContains("say 'Hello!'")
        .replyText("Hello!");

    // Use the official OpenAI SDK
    var client = OpenAIOkHttpClient.builder()
        .apiKey("test-key")
        .baseUrl(mokksy.baseUrl() + "/v1")
        .build();

    var result = client.chat().completions().create(
        ChatCompletionCreateParams.builder()
            .model("gpt-6-luna")
            .addUserMessage("Just say 'Hello!'")
            .build());

    System.out.println(result.choices().get().get(0).message().get().content().get()); // Hello!
    assertThat(result.choices().get().get(0).message().get().content()).contains("Hello!");
}
// snips-end: java_home_openai_chat_completion
    }
}
