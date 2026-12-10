package dev.mokksy.client.kt.smoke

import dev.langchain4j.data.message.UserMessage.userMessage
import dev.langchain4j.kotlin.model.chat.chat
import dev.langchain4j.model.anthropic.AnthropicChatModel
import dev.mokksy.client.kt.anthropic.messages
import dev.mokksy.client.kt.mokksy
import dev.mokksy.client.kt.responds
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import java.util.UUID

internal class AnthropicLc4jSmokeTest {
    private val modelName = "claude-${UUID.randomUUID()}"

    @AfterEach
    suspend fun afterEach() = mokksy.verifyNoUnexpectedRequests()

    @Test
    suspend fun `should respond to chat`() {
        mokksy.anthropic().messages {
            model = modelName
            userMessageContains("Lc4j anthropic smoke")
        } responds { assistantContent = "Hello" }
        val model = AnthropicChatModel.builder().apiKey("foo").baseUrl(mokksy.baseUrl() + "/v1")
            .modelName(modelName).build()

        model.chat { messages += userMessage("Run the Lc4j anthropic smoke test") }.aiMessage().text() shouldBe "Hello"
    }
}
