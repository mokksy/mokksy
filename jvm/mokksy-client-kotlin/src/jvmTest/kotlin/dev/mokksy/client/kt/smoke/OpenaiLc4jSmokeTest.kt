package dev.mokksy.client.kt.smoke

import dev.langchain4j.data.message.UserMessage.userMessage
import dev.langchain4j.kotlin.model.chat.chat
import dev.langchain4j.model.chat.request.ChatRequest
import dev.langchain4j.model.chat.response.ChatResponse
import dev.langchain4j.model.chat.response.StreamingChatResponseHandler
import dev.langchain4j.model.openai.OpenAiChatModel
import dev.langchain4j.model.openai.OpenAiStreamingChatModel
import dev.langchain4j.model.output.FinishReason
import dev.mokksy.client.kt.mokksy
import dev.mokksy.client.kt.responds
import dev.mokksy.client.kt.respondsStream
import io.kotest.matchers.shouldBe
import org.awaitility.kotlin.await
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import java.util.concurrent.atomic.AtomicReference
import kotlin.random.Random
import kotlin.time.Duration.Companion.milliseconds

internal class OpenaiLc4jSmokeTest {
    private val modelName = "gpt-lc4j-${Random.nextInt(100000)}"

    @AfterEach
    suspend fun afterEach() = mokksy.verifyNoUnexpectedRequests()

    @Test
    suspend fun `should respond to chat completion`() {
        mokksy.openai().chat().model(modelName).userMessageContains("Lc4j chat smoke") responds {
            text = "Hello"
            finishReason = "stop"
            delay = 20.milliseconds
        }
        val model = OpenAiChatModel.builder().apiKey("foo").baseUrl(mokksy.baseUrl() + "/v1")
            .modelName(modelName).build()

        val result = model.chat { messages += userMessage("Please run the Lc4j chat smoke test") }

        result.finishReason() shouldBe FinishReason.STOP
        result.aiMessage().text() shouldBe "Hello"
    }

    @Test
    suspend fun `should stream chat completion`() {
        mokksy.openai().chat().model(modelName).userMessageContains("Lc4j stream smoke") respondsStream {
            chunks = listOf("Yellow", " submarine")
            finishReason = "stop"
        }
        val model =
            OpenAiStreamingChatModel.builder().apiKey("foo").baseUrl(mokksy.baseUrl() + "/v1")
                .modelName(modelName).build()
        val done = AtomicReference<ChatResponse>()

        model.chat(
            ChatRequest.builder().messages(userMessage("Please run the Lc4j stream smoke test")).build(),
            object : StreamingChatResponseHandler {
                override fun onCompleteResponse(completeResponse: ChatResponse) = done.set(completeResponse)

                override fun onPartialResponse(partialResponse: String) = Unit

                override fun onError(error: Throwable) = throw error
            },
        )

        await.untilAsserted { done.get()?.aiMessage()?.text() shouldBe "Yellow submarine" }
        done.get().finishReason() shouldBe FinishReason.STOP
    }
}
