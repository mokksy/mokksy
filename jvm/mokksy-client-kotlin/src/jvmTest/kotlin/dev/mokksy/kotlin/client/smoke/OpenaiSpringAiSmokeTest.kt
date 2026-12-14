package dev.mokksy.kotlin.client.smoke

import dev.mokksy.kotlin.client.ScopedMokksyTest
import dev.mokksy.kotlin.client.responds
import dev.mokksy.kotlin.client.respondsStream
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.reactor.awaitSingle
import org.junit.jupiter.api.Test
import org.springframework.ai.chat.client.ChatClient
import org.springframework.ai.openai.OpenAiChatModel
import org.springframework.ai.openai.OpenAiChatOptions
import org.springframework.ai.openai.api.OpenAiApi
import kotlin.random.Random

internal class OpenaiSpringAiSmokeTest : ScopedMokksyTest() {
    private val modelName = "gpt-springai-${Random.nextInt(100000)}"
    private val chatClient =
        ChatClient.builder(
            OpenAiChatModel.builder()
                .openAiApi(OpenAiApi.builder().apiKey("demo-key").baseUrl(mokksy.baseUrl()).build())
                .build(),
        ).build()

    private fun request(system: String) =
        chatClient.prompt().system(system).user("Just say 'Hello!'")
            .options(OpenAiChatOptions.builder().model(modelName).build())

    @Test
    suspend fun `should respond to chat completion`() {
        // [CLIENT-27]
        mokksy.openai().chat().model(modelName).systemMessageContains("SpringAI merchant") responds {
            text = "Welcome!"
            finishReason = "stop"
        }

        val result = request("You are a SpringAI merchant").call().chatResponse()?.result

        result?.output?.text shouldBe "Welcome!"
        result?.metadata?.finishReason shouldBe "STOP"
    }

    @Test
    suspend fun `should stream chat completion`() {
        // [CLIENT-27]
        mokksy.openai().chat().model(modelName).systemMessageContains("SpringAI pirate") respondsStream {
            chunks = listOf("Ahoy", " there,", " matey!")
            finishReason = "stop"
        }

        val text =
            request("You are a SpringAI pirate").stream().chatResponse().collectList().awaitSingle()
                .mapNotNull { it.result.output.text }.joinToString("")

        text shouldBe "Ahoy there, matey!"
    }
}
