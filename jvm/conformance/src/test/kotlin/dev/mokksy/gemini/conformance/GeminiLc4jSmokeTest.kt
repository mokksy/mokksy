package dev.mokksy.gemini.conformance

import dev.langchain4j.data.message.UserMessage.userMessage
import dev.langchain4j.data.segment.TextSegment
import dev.langchain4j.model.chat.request.ChatRequest
import dev.langchain4j.model.googleai.GoogleAiEmbeddingModel
import dev.langchain4j.model.googleai.GoogleAiGeminiChatModel
import dev.mokksy.kotlin.client.gemini.responds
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
        mokksy.gemini().model(modelName, "v1beta") responds { content = "Hello" }
        val model = GoogleAiGeminiChatModel.builder().baseUrl(mokksy.baseUrl() + "/v1beta").apiKey("foo").build()

        val request = ChatRequest.builder().modelName(modelName).messages(userMessage("Say Hello")).build()

        model.chat(request).aiMessage().text() shouldBe "Hello"
    }

    @Test
    suspend fun `should embed several texts`() {
        // [GEMINI-9, GEMINI-11]
        val embeddingModel = "gemini-embedding-001-${UUID.randomUUID()}"
        mokksy
            .gemini()
            .embed(embeddingModel, "v1beta")
            .inputContains("first")
            .replyEmbeddings(floatArrayOf(0f, 0.5f), floatArrayOf(1f, 0.5f))
        val model =
            GoogleAiEmbeddingModel
                .builder()
                .baseUrl(mokksy.baseUrl() + "/v1beta")
                .apiKey("foo")
                .modelName(embeddingModel)
                .build()

        val response = model.embedAll(listOf(TextSegment.from("first"), TextSegment.from("second")))

        response.content().map { it.vector().toList() } shouldBe listOf(listOf(0f, 0.5f), listOf(1f, 0.5f))
    }

    @Test
    suspend fun `should embed one text on embedContent`() {
        // [GEMINI-9, GEMINI-11]
        val embeddingModel = "gemini-embedding-001-${UUID.randomUUID()}"
        mokksy.gemini().embed(embeddingModel, "v1beta").replyEmbeddings(floatArrayOf(0.5f, 1f))
        val model =
            GoogleAiEmbeddingModel
                .builder()
                .baseUrl(mokksy.baseUrl() + "/v1beta")
                .apiKey("foo")
                .modelName(embeddingModel)
                .build()

        model.embed("first").content().vector().toList() shouldBe listOf(0.5f, 1f)
    }
}
