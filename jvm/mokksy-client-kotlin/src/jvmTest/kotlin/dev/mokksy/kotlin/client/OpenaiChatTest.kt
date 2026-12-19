package dev.mokksy.kotlin.client

import com.openai.errors.InternalServerException
import com.openai.models.ChatModel
import com.openai.models.chat.completions.ChatCompletionCreateParams
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.comparables.shouldBeGreaterThan
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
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
        // [KT-30, SRV-70, CLIENT-21, CLIENT-27]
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
        timed.value.modelOrThrow() shouldBe modelName
        timed.value.choicesOrThrow().first().messageOrThrow().content().orElseThrow() shouldBe "Hello"
    }

    @Test
    suspend fun `should stream chat completion`() {
        // [KT-30, CLIENT-27]
        val testModel = modelName
        mokksy.openai().chat().model(testModel).userMessageContains("stream me") respondsStream {
            chunks = listOf("All", " we", " need", " is", " Love")
            finishReason = "stop"
            delayBetweenChunks = 10.milliseconds
        }

        val sb = StringBuilder()
        client.chat().completions().createStreaming(params("stream me")).use { s ->
            s
                .stream()
                .flatMap { it.choicesOrThrow().stream() }
                .flatMap { it.deltaOrThrow().content().stream() }
                .forEach(sb::append)
        }
        sb.toString() shouldBe "All we need is Love"
    }

    @Test
    suspend fun `should respond with error 500`() {
        // [KT-30, CLIENT-23, CLIENT-27]
        val testModel = modelName
        mokksy.openai().chat().model(testModel).userMessageContains("explode") respondsError {
            status = 500
            body = """{"error":{"type":"server_error","code":"ERR_SOMETHING","message":"boom","param":"foo"}}"""
        }

        val e = shouldThrow<InternalServerException> { client.chat().completions().create(params("explode")) }
        e.code().orElseThrow() shouldBe "ERR_SOMETHING"
        e.param().orElseThrow() shouldBe "foo"
    }
}
