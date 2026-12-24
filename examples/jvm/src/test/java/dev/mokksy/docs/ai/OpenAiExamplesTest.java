package dev.mokksy.docs.ai;

import com.openai.client.OpenAIClient;
import com.openai.client.okhttp.OpenAIOkHttpClient;
import com.openai.models.chat.completions.ChatCompletionCreateParams;
import dev.langchain4j.model.openai.OpenAiChatModel;
import dev.mokksy.client.MokksyServer;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class OpenAiExamplesTest {
    private final MokksyServer mokksy = MokksyServer.shared().scope();

    @AfterEach
    void afterEach() {
        mokksy.close();
    }

    private OpenAIClient client() {
// snips-start: java_openai_client
var client = OpenAIOkHttpClient.builder()
    .apiKey("test-key")
    .baseUrl(mokksy.baseUrl() + "/v1")
    .build();
// snips-end: java_openai_client
        return client;
    }

    @Test
    void chat() {
        // [SRV-80]
        var client = client();
// snips-start: java_openai_chat
mokksy.openai().chat()
    .model("gpt-6-luna")
    .userMessageContains("say 'Hello!'")
    .replyText("Hello!");

var result = client.chat().completions().create(
    ChatCompletionCreateParams.builder()
        .model("gpt-6-luna")
        .addUserMessage("Just say 'Hello!'")
        .build());
System.out.println(result.choices().get().get(0).message().get().content().orElseThrow()); // Hello!
// snips-end: java_openai_chat
        assertThat(result.choices().get().get(0).message().get().content()).contains("Hello!");
    }

    @Test
    void streaming() {
        // [SRV-80, SRV-71]
        var client = client();
// snips-start: java_openai_stream
mokksy.openai().chat()
    .userMessageContains("count")
    .delayBetweenChunks(Duration.ofMillis(50))
    .replyStream(List.of("One", ", two", ", three"));

try (var response = client.chat().completions().createStreaming(
    ChatCompletionCreateParams.builder()
        .model("gpt-6-luna")
        .addUserMessage("count to three")
        .build())) {
    response.stream()
        .flatMap(chunk -> chunk.choices().get().stream())
        .flatMap(choice -> choice.delta().get().content().stream())
        .forEach(System.out::print);
}
// snips-end: java_openai_stream
    }

    @Test
    void otherEndpoints() {
        // [CLIENT-20, CLIENT-23]
// snips-start: java_openai_errors
mokksy.openai().chat().userMessageContains("boom").replyError(500,
    "{\"error\":{\"message\":\"The server had an error\",\"type\":\"server_error\"}}",
    "application/json");
// snips-end: java_openai_errors

// snips-start: java_openai_responses
mokksy.openai().responses().userMessageContains("weather").replyText("Sunny");
// snips-end: java_openai_responses

// snips-start: java_openai_tool_calls
mokksy.openai().responses()
    .userMessageContains("weather")
    .toolCall("get_weather", "{\"city\":\"Tallinn\"}")
    .replyToolCalls();                     // streaming: replyStream(List.of())
// snips-end: java_openai_tool_calls

// snips-start: java_openai_embeddings
mokksy.openai().embeddings().inputContains("fox").replyEmbeddings(new float[] {0.1f, 0.2f, 0.3f});
// snips-end: java_openai_embeddings

// snips-start: java_openai_moderations
mokksy.openai().moderation()
    .inputContains("attack")
    .category("violence", 0.98, "text")
    .replyFlagged(true);
// snips-end: java_openai_moderations
    }

    @Test
    void langChain4j() {
        // [SRV-80]
// snips-start: java_openai_langchain4j
mokksy.openai().chat().userMessageContains("LangChain4j").replyText("Hello");

var model = OpenAiChatModel.builder()
    .apiKey("test-key")
    .baseUrl(mokksy.baseUrl() + "/v1")
    .modelName("gpt-6-luna")
    .build();

System.out.println(model.chat("Hi from LangChain4j")); // Hello
// snips-end: java_openai_langchain4j
        assertThat(model.chat("Hi again from LangChain4j")).isEqualTo("Hello");
    }
}
