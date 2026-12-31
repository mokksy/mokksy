package dev.mokksy.docs.ai

import dev.langchain4j.model.ollama.OllamaChatModel
import dev.mokksy.docs.mokksy.sharedMokksy
import io.kotest.matchers.shouldBe
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test

class OllamaExamplesKotlinTest {
    private val mokksy = sharedMokksy.scope()

    @AfterEach
    fun afterEach() {
        mokksy.close()
    }

    @Test
    fun `stubs`() {
        // [SRV-86, CLIENT-20]
        runBlocking {
// snips-start: kotlin_ollama_chat
mokksy.ollama.chat { model = "llama3"; userMessageContains("say hello") } reply {
    text = "Hello!"
}
// snips-end: kotlin_ollama_chat

// snips-start: kotlin_ollama_generate
mokksy.ollama.generate { model = "llama3"; promptContains("sky") } reply {
    text = "Blue"
}
// snips-end: kotlin_ollama_generate

// snips-start: kotlin_ollama_stream
mokksy.ollama.chat { userMessageContains("count") } replyStream {
    chunks = listOf("One", ", two", ", three")
    chunkDelay = 50.milliseconds
}
// snips-end: kotlin_ollama_stream

// snips-start: kotlin_ollama_embeddings
mokksy.ollama.embed { model = "all-minilm" }.replyEmbeddings(floatArrayOf(0.1f, 0.2f))
// snips-end: kotlin_ollama_embeddings
        }
    }

    @Test
    fun `LangChain4j`() {
        // [SRV-86]
        runBlocking {
// snips-start: kotlin_ollama_langchain4j
mokksy.ollama.chat { model = "llama3"; userMessageContains("LangChain4j") } reply { text = "Hello" }

val model = OllamaChatModel.builder()
    .baseUrl(mokksy.baseUrl())
    .modelName("llama3")
    .build()

println(model.chat("Hi from LangChain4j")) // Hello
// snips-end: kotlin_ollama_langchain4j
model.chat("Hi again from LangChain4j") shouldBe "Hello"
        }
    }
}
