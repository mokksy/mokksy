package dev.mokksy.kotlin.client.smoke

import dev.langchain4j.data.message.UserMessage.userMessage
import dev.langchain4j.kotlin.model.chat.chat
import dev.langchain4j.model.ollama.OllamaChatModel
import dev.mokksy.kotlin.client.ScopedMokksyTest
import dev.mokksy.kotlin.client.ollama.responds
import dev.mokksy.kotlin.client.ollama.respondsStream
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.reactor.awaitSingle
import org.junit.jupiter.api.Test
import org.springframework.ai.chat.client.ChatClient
import org.springframework.ai.ollama.OllamaChatModel as SpringOllamaChatModel
import org.springframework.ai.ollama.api.OllamaApi
import org.springframework.ai.ollama.api.OllamaChatOptions
import kotlin.random.Random

internal class OllamaSmokeTest : ScopedMokksyTest() {
    private val modelName = "llama-${Random.nextInt(100000)}"

    @Test
    suspend fun `langchain4j should respond to chat`() {
        // [CLIENT-27]
        mokksy.ollama().chat().model(modelName).userMessageContains("Lc4j chat smoke") responds { text = "Hello" }
        val model = OllamaChatModel.builder().baseUrl(mokksy.baseUrl()).modelName(modelName).build()

        model.chat { messages += userMessage("Run the Lc4j chat smoke test") }
            .aiMessage().text() shouldBe "Hello"
    }

    @Test
    suspend fun `should stream a response flow`() {
        // [KT-32, CLIENT-27]
        var emitted = 0
        mokksy.ollama().chat().model(modelName).systemMessageContains("flow stream") respondsStream {
            responseFlow =
                flow {
                    for (chunk in listOf("from", " a flow")) {
                        emitted++
                        emit(chunk)
                    }
                }
        }
        emitted shouldBe 2

        val text = springRequest("You are flow stream").stream().chatResponse().collectList().awaitSingle()
            .mapNotNull { it.result.output.text }.joinToString("")

        text shouldBe "from a flow"
    }

    private fun springRequest(system: String) =
        ChatClient.builder(
            SpringOllamaChatModel.builder()
                .ollamaApi(OllamaApi.builder().baseUrl(mokksy.baseUrl()).build()).build(),
        ).build().prompt().system(system).user("Just say 'Hello!'")
            .options(OllamaChatOptions.builder().model(modelName).build())

    @Test
    suspend fun `spring ai should respond to chat`() {
        // [CLIENT-27]
        mokksy.ollama().chat().model(modelName).systemMessageContains("SpringAI chat") responds { text = "Hi there" }

        springRequest("You are SpringAI chat").call().chatResponse()?.result?.output?.text shouldBe "Hi there"
    }

    @Test
    suspend fun `spring ai should stream chat`() {
        // [CLIENT-27]
        mokksy.ollama().chat().model(modelName).systemMessageContains("SpringAI stream") respondsStream {
            chunks = listOf("Ahoy", " matey")
        }

        val text = springRequest("You are SpringAI stream").stream().chatResponse().collectList().awaitSingle()
            .mapNotNull { it.result.output.text }.joinToString("")

        text shouldBe "Ahoy matey"
    }
}
