package dev.mokksy.docs.ai

import dev.mokksy.kotlin.client.MokksyServer
import dev.mokksy.kotlin.client.responds
import dev.mokksy.kotlin.client.start
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Test
import org.springframework.ai.chat.client.ChatClient
import org.springframework.ai.openai.OpenAiChatModel
import org.springframework.ai.openai.OpenAiChatOptions

class SpringAiExamplesKotlinTest {
    @Test
    fun `Spring AI`() {
        // [SRV-80]
        runBlocking {
            MokksyServer.start().use { mokksy ->
// snips-start: kotlin_openai_spring_ai
mokksy.openai().chat().userMessageContains("Spring AI") responds { text = "Hello" }

val options = OpenAiChatOptions.builder()
    .apiKey("test-key")
    .baseUrl("${mokksy.baseUrl()}/v1")
    .model("gpt-6-luna")
    .build()
val chatClient = ChatClient.create(OpenAiChatModel.builder().options(options).build())

println(chatClient.prompt().user("Hi from Spring AI").call().content()) // Hello
// snips-end: kotlin_openai_spring_ai
chatClient.prompt().user("Hi from Spring AI").call().content() shouldBe "Hello"
            }
        }
    }
}
