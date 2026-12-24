package dev.mokksy.docs.ai

import com.anthropic.client.AnthropicClient
import com.anthropic.client.okhttp.AnthropicOkHttpClient
import com.anthropic.models.messages.MessageCreateParams
import dev.langchain4j.model.anthropic.AnthropicChatModel
import dev.mokksy.docs.mokksy.sharedMokksy
import dev.mokksy.kotlin.client.responds
import dev.mokksy.kotlin.client.respondsError
import dev.mokksy.kotlin.client.respondsStream
import io.kotest.matchers.shouldBe
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test

class AnthropicExamplesKotlinTest {
    private val mokksy = sharedMokksy.scope()

    @AfterEach
    fun afterEach() {
        mokksy.close()
    }

    private fun client(): AnthropicClient {
// snips-start: kotlin_anthropic_client
val client = AnthropicOkHttpClient.builder()
    .apiKey("test-key")
    .baseUrl(mokksy.baseUrl())
    .build()
// snips-end: kotlin_anthropic_client
        return client
    }

    @Test
    fun `messages`() {
        // [SRV-82]
        runBlocking {
val client = client()
// snips-start: kotlin_anthropic_messages
mokksy.anthropic().messages()
    .model("claude-sonnet-4-5")
    .userMessageContains("say 'Hello!'") responds {
    text = "Hello!"
    finishReason = "end_turn"
}

val message = client.messages().create(
    MessageCreateParams.builder()
        .model("claude-sonnet-4-5")
        .maxTokens(100)
        .addUserMessage("Just say 'Hello!'")
        .build(),
)
println(message.content().first().text().get().text()) // Hello!
// snips-end: kotlin_anthropic_messages
message.content().first().text().get().text() shouldBe "Hello!"
        }
    }

    @Test
    fun `stream and errors`() {
        // [SRV-82, CLIENT-23]
        runBlocking {
// snips-start: kotlin_anthropic_stream
mokksy.anthropic().messages().userMessageContains("count") respondsStream {
    chunks = listOf("One", ", two", ", three")
    delayBetweenChunks = 50.milliseconds
}
// snips-end: kotlin_anthropic_stream

// snips-start: kotlin_anthropic_errors
mokksy.anthropic().messages().userMessageContains("boom") respondsError {
    status = 529
    body = """{"type":"error","error":{"type":"overloaded_error","message":"Overloaded"}}"""
}
// snips-end: kotlin_anthropic_errors
        }
    }

    @Test
    fun `LangChain4j`() {
        // [SRV-82]
        runBlocking {
// snips-start: kotlin_anthropic_langchain4j
mokksy.anthropic().messages().model("claude-sonnet-4-5").userMessageContains("LangChain4j") responds { text = "Hello" }

val model = AnthropicChatModel.builder()
    .apiKey("test-key")
    .baseUrl("${mokksy.baseUrl()}/v1")
    .modelName("claude-sonnet-4-5")
    .build()

println(model.chat("Hi from LangChain4j")) // Hello
// snips-end: kotlin_anthropic_langchain4j
model.chat("Hi again from LangChain4j") shouldBe "Hello"
        }
    }
}
