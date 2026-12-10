package dev.mokksy.client.kt

import com.anthropic.client.okhttp.AnthropicOkHttpClient
import com.anthropic.models.messages.MessageCreateParams
import com.openai.errors.InternalServerException
import com.openai.models.ChatModel
import com.openai.models.chat.completions.ChatCompletionCreateParams
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.comparables.shouldBeGreaterThan
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import kotlin.random.Random
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.measureTimedValue

internal class OpenaiChatTest : AbstractOpenaiTest() {
    @Suppress("DEPRECATION") // seed is deprecated by OpenAI, but clients still send it
    private fun params(user: String) =
        ChatCompletionCreateParams.builder()
            .model(ChatModel.of(modelName))
            .seed(seedValue.toLong())
            .temperature(temperatureValue)
            .addUserMessage(user)
            .build()

    @Test
    suspend fun `should respond to chat completion with delay`() {
        val testSeed = seedValue
        val testModel = modelName
        mokksy.openai().chat()
            .model(testModel).seed(testSeed).temperature(temperatureValue)
            .userMessageContains("say hello") responds {
            text = "Hello"
            finishReason = "stop"
            delay = 200.milliseconds
        }

        val timed = measureTimedValue { client.chat().completions().create(params("please say hello")) }

        timed.duration shouldBeGreaterThan 200.milliseconds
        timed.value.validate()
        timed.value.model() shouldBe modelName
        timed.value.choices().first().message().content().orElseThrow() shouldBe "Hello"
    }

    @Test
    suspend fun `should stream chat completion`() {
        val testModel = modelName
        mokksy.openai().chat().model(testModel).userMessageContains("stream me") respondsStream {
            chunks = listOf("All", " we", " need", " is", " Love")
            finishReason = "stop"
            delayBetweenChunks = 10.milliseconds
        }

        val sb = StringBuilder()
        client.chat().completions().createStreaming(params("stream me")).use { s ->
            s.stream().flatMap { it.choices().stream() }.flatMap { it.delta().content().stream() }.forEach(sb::append)
        }
        sb.toString() shouldBe "All we need is Love"
    }

    @Test
    suspend fun `should respond with error 500`() {
        val testModel = modelName
        mokksy.openai().chat().model(testModel).userMessageContains("explode") respondsError {
            status = 500
            body = """{"error":{"type":"server_error","code":"ERR_SOMETHING","message":"boom","param":"foo"}}"""
        }

        val e = shouldThrow<InternalServerException> { client.chat().completions().create(params("explode")) }
        e.code().orElseThrow() shouldBe "ERR_SOMETHING"
        e.param().orElseThrow() shouldBe "foo"
    }

    @Test
    suspend fun `should respond to anthropic messages sync and stream`() {
        val m = "claude-${Random.nextInt(100000)}"
        mokksy.anthropic().messages().model(m).userMessageContains("anthropic sync") responds { text = "Hi" }
        mokksy.anthropic().messages().model(m).userMessageContains("anthropic stream") respondsStream {
            chunks = listOf("A", "B")
        }
        val anthropic = AnthropicOkHttpClient.builder().apiKey("dummy").baseUrl(mokksy.baseUrl()).build()
        fun p(t: String) = MessageCreateParams.builder().model(m).maxTokens(50).addUserMessage(t).build()

        anthropic.messages().create(p("anthropic sync")).content().first().text().orElseThrow().text() shouldBe "Hi"

        val sb = StringBuilder()
        anthropic.messages().createStreaming(p("anthropic stream")).use { s ->
            s.stream().flatMap { it.contentBlockDelta().stream() }.forEach {
                sb.append(it.delta().text().orElseThrow().text())
            }
        }
        sb.toString() shouldBe "AB"
    }
}
