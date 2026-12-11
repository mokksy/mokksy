package dev.mokksy.gemini.conformance

import dev.langchain4j.data.message.UserMessage.userMessage
import dev.langchain4j.model.chat.request.ChatRequest
import dev.langchain4j.model.googleai.GoogleAiGeminiChatModel
import dev.mokksy.client.kt.gemini.generateContent
import dev.mokksy.client.kt.gemini.responds
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import java.util.UUID

internal class GeminiLc4jSmokeTest {
    private val modelName = "gemini-${UUID.randomUUID()}"

    @AfterEach
    suspend fun afterEach() = mokksy.verifyNoUnexpectedRequests()

    @Test
    suspend fun `should respond to chat`() {
        mokksy.gemini().generateContent { model = modelName } responds { content = "Hello" }
        val model = GoogleAiGeminiChatModel.builder().baseUrl(mokksy.baseUrl()).apiKey("foo").build()

        val request = ChatRequest.builder().modelName(modelName).messages(userMessage("Say Hello")).build()

        model.chat(request).aiMessage().text() shouldBe "Hello"
    }
}
