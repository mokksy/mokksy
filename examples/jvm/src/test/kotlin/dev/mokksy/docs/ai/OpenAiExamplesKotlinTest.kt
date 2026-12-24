package dev.mokksy.docs.ai

import com.openai.client.OpenAIClient
import com.openai.client.okhttp.OpenAIOkHttpClient
import com.openai.models.chat.completions.ChatCompletionCreateParams
import dev.langchain4j.model.openai.OpenAiChatModel
import dev.mokksy.docs.mokksy.sharedMokksy
import dev.mokksy.kotlin.client.openai.responds
import dev.mokksy.kotlin.client.responds
import dev.mokksy.kotlin.client.respondsError
import dev.mokksy.kotlin.client.respondsStream
import io.kotest.matchers.shouldBe
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test

class OpenAiExamplesKotlinTest {
    private val mokksy = sharedMokksy.scope()

    @AfterEach
    fun afterEach() {
        mokksy.close()
    }

    private fun client(): OpenAIClient {
// snips-start: kotlin_openai_client
val client = OpenAIOkHttpClient.builder()
    .apiKey("test-key")
    .baseUrl("${mokksy.baseUrl()}/v1")
    .build()
// snips-end: kotlin_openai_client
        return client
    }

    @Test
    fun `chat`() {
        // [SRV-80]
        runBlocking {
val client = client()
// snips-start: kotlin_openai_chat
mokksy.openai().chat()
    .model("gpt-6-luna")
    .userMessageContains("say 'Hello!'") responds {
    text = "Hello!"
    finishReason = "stop"
}

val result = client.chat().completions().create(
    ChatCompletionCreateParams.builder()
        .model("gpt-6-luna")
        .addUserMessage("Just say 'Hello!'")
        .build(),
)
println(result.choices().get().first().message().get().content().get()) // Hello!
// snips-end: kotlin_openai_chat
result.choices().get().first().message().get().content().get() shouldBe "Hello!"
        }
    }

    @Test
    fun `streaming`() {
        // [SRV-80, SRV-71]
        runBlocking {
val client = client()
// snips-start: kotlin_openai_stream
mokksy.openai().chat().userMessageContains("count") respondsStream {
    chunks = listOf("One", ", two", ", three")
    delayBetweenChunks = 50.milliseconds
}

client.chat().completions().createStreaming(
    ChatCompletionCreateParams.builder()
        .model("gpt-6-luna")
        .addUserMessage("count to three")
        .build(),
).use { response ->
    response.stream().forEach { chunk ->
        chunk.choices().get().forEach { choice -> choice.delta().get().content().ifPresent(::print) }
    }
}
// snips-end: kotlin_openai_stream
        }
    }

    @Test
    fun `other endpoints`() {
        // [CLIENT-20, CLIENT-23]
        runBlocking {
// snips-start: kotlin_openai_errors
mokksy.openai().chat().userMessageContains("boom") respondsError {
    status = 500
    body = """{"error":{"message":"The server had an error","type":"server_error"}}"""
}
// snips-end: kotlin_openai_errors

// snips-start: kotlin_openai_responses
mokksy.openai().responses().userMessageContains("weather") responds {
    text = "Sunny"
}
// snips-end: kotlin_openai_responses

// snips-start: kotlin_openai_tool_calls
mokksy.openai().responses()
    .userMessageContains("weather")
    .toolCall("get_weather", """{"city":"Tallinn"}""")
    .replyToolCalls()                      // streaming: replyStream(emptyList())
// snips-end: kotlin_openai_tool_calls

// snips-start: kotlin_openai_embeddings
mokksy.openai().embeddings().inputContains("fox") responds {
    embeddings(listOf(0.1f, 0.2f, 0.3f))
}
// snips-end: kotlin_openai_embeddings

// snips-start: kotlin_openai_moderations
mokksy.openai().moderation().inputContains("attack") responds {
    flagged = true
    category("violence", 0.98, listOf("text"))
}
// snips-end: kotlin_openai_moderations
        }
    }

    @Test
    fun `LangChain4j`() {
        // [SRV-80]
        runBlocking {
// snips-start: kotlin_openai_langchain4j
mokksy.openai().chat().userMessageContains("LangChain4j") responds { text = "Hello" }

val model = OpenAiChatModel.builder()
    .apiKey("test-key")
    .baseUrl("${mokksy.baseUrl()}/v1")
    .modelName("gpt-6-luna")
    .build()

println(model.chat("Hi from LangChain4j")) // Hello
// snips-end: kotlin_openai_langchain4j
model.chat("Hi again from LangChain4j") shouldBe "Hello"
        }
    }
}
