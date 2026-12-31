package dev.mokksy.docs.ai;

import dev.langchain4j.model.ollama.OllamaChatModel;
import dev.mokksy.client.Mokksy;
import dev.mokksy.client.MokksyScope;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class OllamaExamplesTest {
    private final MokksyScope mokksy = Mokksy.shared().scope();

    @AfterEach
    void afterEach() {
        mokksy.close();
    }

    @Test
    void stubs() {
        // [SRV-86, CLIENT-20]
// snips-start: java_ollama_chat
mokksy.ollama().chat().model("llama3").userMessageContains("say hello").replyText("Hello!");
// snips-end: java_ollama_chat

// snips-start: java_ollama_generate
mokksy.ollama().generate().model("llama3").promptContains("sky").replyText("Blue");
// snips-end: java_ollama_generate

// snips-start: java_ollama_stream
mokksy.ollama().chat()
    .userMessageContains("count")
    .replyStream(List.of("One", ", two", ", three"), r -> r.chunkDelay(Duration.ofMillis(50)));
// snips-end: java_ollama_stream

// snips-start: java_ollama_embeddings
mokksy.ollama().embed().model("all-minilm").replyEmbeddings(new float[] {0.1f, 0.2f});
// snips-end: java_ollama_embeddings
    }

    @Test
    void langChain4j() {
        // [SRV-86]
// snips-start: java_ollama_langchain4j
mokksy.ollama().chat().model("llama3").userMessageContains("LangChain4j").replyText("Hello");

var model = OllamaChatModel.builder()
    .baseUrl(mokksy.baseUrl())
    .modelName("llama3")
    .build();

System.out.println(model.chat("Hi from LangChain4j")); // Hello
// snips-end: java_ollama_langchain4j
        assertThat(model.chat("Hi again from LangChain4j")).isEqualTo("Hello");
    }
}
