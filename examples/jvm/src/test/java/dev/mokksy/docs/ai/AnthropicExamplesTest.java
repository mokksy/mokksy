package dev.mokksy.docs.ai;

import com.anthropic.client.AnthropicClient;
import com.anthropic.client.okhttp.AnthropicOkHttpClient;
import com.anthropic.models.messages.MessageCreateParams;
import dev.langchain4j.model.anthropic.AnthropicChatModel;
import dev.mokksy.client.MokksyServer;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class AnthropicExamplesTest {
    private final MokksyServer mokksy = MokksyServer.shared().scope();

    @AfterEach
    void afterEach() {
        mokksy.close();
    }

    private AnthropicClient client() {
// snips-start: java_anthropic_client
var client = AnthropicOkHttpClient.builder()
    .apiKey("test-key")
    .baseUrl(mokksy.baseUrl())
    .build();
// snips-end: java_anthropic_client
        return client;
    }

    @Test
    void messages() {
        // [SRV-82]
        var client = client();
// snips-start: java_anthropic_messages
mokksy.anthropic().messages()
    .model("claude-sonnet-4-5")
    .userMessageContains("say 'Hello!'")
    .replyText("Hello!");

var message = client.messages().create(
    MessageCreateParams.builder()
        .model("claude-sonnet-4-5")
        .maxTokens(100)
        .addUserMessage("Just say 'Hello!'")
        .build());
System.out.println(message.content().get(0).asText().text()); // Hello!
// snips-end: java_anthropic_messages
        assertThat(message.content().get(0).asText().text()).isEqualTo("Hello!");
    }

    @Test
    void streamAndErrors() {
        // [SRV-82, CLIENT-23]
// snips-start: java_anthropic_stream
mokksy.anthropic().messages()
    .userMessageContains("count")
    .delayBetweenChunks(Duration.ofMillis(50))
    .replyStream(List.of("One", ", two", ", three"));
// snips-end: java_anthropic_stream

// snips-start: java_anthropic_errors
mokksy.anthropic().messages().userMessageContains("boom").replyError(529,
    "{\"type\":\"error\",\"error\":{\"type\":\"overloaded_error\",\"message\":\"Overloaded\"}}",
    "application/json");
// snips-end: java_anthropic_errors
    }

    @Test
    void langChain4j() {
        // [SRV-82]
// snips-start: java_anthropic_langchain4j
mokksy.anthropic().messages().model("claude-sonnet-4-5").userMessageContains("LangChain4j").replyText("Hello");

var model = AnthropicChatModel.builder()
    .apiKey("test-key")
    .baseUrl(mokksy.baseUrl() + "/v1")
    .modelName("claude-sonnet-4-5")
    .build();

System.out.println(model.chat("Hi from LangChain4j")); // Hello
// snips-end: java_anthropic_langchain4j
        assertThat(model.chat("Hi again from LangChain4j")).isEqualTo("Hello");
    }
}
