package dev.mokksy.kotlin.client

import com.openai.client.OpenAIClient
import com.openai.client.okhttp.OpenAIOkHttpClient
import com.openai.errors.RateLimitException
import com.openai.models.chat.completions.ChatCompletionCreateParams
import com.openai.models.chat.completions.ChatCompletionMessage
import io.kotest.assertions.json.shouldEqualJson
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import kotlin.time.Duration.Companion.seconds

internal class ScenarioTest {
    private fun ask(
        openai: OpenAIClient,
        content: String,
    ): ChatCompletionMessage =
        openai
            .chat()
            .completions()
            .create(ChatCompletionCreateParams.builder().model("gpt-4o").addUserMessage(content).build())
            .choicesOrThrow()
            .first()
            .messageOrThrow()

    @Test
    suspend fun `rate limited once, then answers, and calls a tool for another prompt`() {
        // [CLIENT-116]
        mokksy.withScope { scope ->
            val chat = scope.openai.chat { model = "gpt-4o" }
            val tallinn = chat { userMessageContains("Tallinn") }
            tallinn.once().replyError(429) {
                message = "Slow down"
                retryAfter = 1.seconds
            }
            val answer = tallinn replyText "Snowy"
            chat { userMessageContains("weather") } reply { toolCall("get_weather", mapOf("city" to "Tallinn")) }
            val openai =
                OpenAIOkHttpClient.builder().apiKey("test-key").baseUrl("${scope.baseUrl()}/v1").maxRetries(0).build()

            val limited = shouldThrow<RateLimitException> { ask(openai, "How is Tallinn?") }
            limited.headers().get().values("retry-after") shouldBe listOf("1")
            ask(openai, "How is Tallinn?").content().get() shouldBe "Snowy"
            val call = ask(openai, "What is the weather?").toolCallsOrThrow().single().asFunction().functionOrThrow()
            call.nameOrThrow() shouldBe "get_weather"
            call.argumentsOrThrow() shouldEqualJson """{"city":"Tallinn"}"""
            answer.verify(1)
        }
    }
}
