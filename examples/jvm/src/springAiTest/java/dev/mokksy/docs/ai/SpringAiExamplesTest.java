package dev.mokksy.docs.ai;

import dev.mokksy.client.Mokksy;
import dev.mokksy.client.MokksyScope;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.openai.OpenAiChatModel;
import org.springframework.ai.openai.OpenAiChatOptions;

import static org.assertj.core.api.Assertions.assertThat;

class SpringAiExamplesTest {
    private final MokksyScope mokksy = Mokksy.shared().scope();

    @AfterEach
    void afterEach() {
        mokksy.close();
    }

    @Test
    void springAi() {
        // [SRV-80]
// snips-start: java_openai_spring_ai
mokksy.openai().chat().userMessageContains("Spring AI").replyText("Hello");

var options = OpenAiChatOptions.builder()
    .apiKey("test-key")
    .baseUrl(mokksy.baseUrl() + "/v1")
    .model("gpt-6-luna")
    .build();
var chatClient = ChatClient.create(OpenAiChatModel.builder().options(options).build());

System.out.println(chatClient.prompt().user("Hi from Spring AI").call().content()); // Hello
// snips-end: java_openai_spring_ai
        assertThat(chatClient.prompt().user("Hi from Spring AI").call().content()).isEqualTo("Hello");
    }
}
