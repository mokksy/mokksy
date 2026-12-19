package dev.mokksy.kotlin.client

import com.openai.models.ChatModel
import com.openai.models.chat.completions.ChatCompletion
import com.openai.models.chat.completions.ChatCompletionCreateParams
import dev.langchain4j.model.chat.response.ChatResponse
import dev.langchain4j.model.chat.response.StreamingChatResponseHandler
import dev.langchain4j.model.ollama.OllamaStreamingChatModel
import io.kotest.assertions.json.shouldEqualJson
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

internal class ToolCallTest : AbstractOpenaiTest() {
    @Test
    suspend fun `should ask for a tool call`() {
        // [CLIENT-24]
        val model = modelName
        mokksy.openai().chat().model(model).toolCall("get_weather", """{"city":"Tallinn"}""").replyToolCalls()

        val completion =
            client.chat().completions().create(
                ChatCompletionCreateParams
                    .builder()
                    .model(ChatModel.of(model))
                    .addUserMessage("Weather?")
                    .build(),
            )

        val choice = completion.choicesOrThrow().first()
        choice.finishReasonOrThrow() shouldBe ChatCompletion.Choice.FinishReason.TOOL_CALLS
        val function = choice.messageOrThrow().toolCallsOrThrow().first().asFunction().functionOrThrow()
        function.nameOrThrow() shouldBe "get_weather"
        function.argumentsOrThrow() shouldEqualJson """{"city":"Tallinn"}"""
    }

    @Test
    suspend fun `should stream an Ollama tool call to LangChain4j`() {
        // [CLIENT-24]
        val model = "llama-$modelName"
        mokksy
            .ollama().chat()
            .model(model)
            .toolCalls("""[{"name":"get_weather","arguments":{"city":"Tallinn"}}]""")
            .replyStream(emptyList())

        val response = CompletableFuture<ChatResponse>()
        OllamaStreamingChatModel
            .builder()
            .baseUrl(mokksy.baseUrl())
            .modelName(model)
            .build()
            .chat(
                "Weather?",
                object : StreamingChatResponseHandler {
                    override fun onPartialResponse(partialResponse: String) = Unit

                    override fun onCompleteResponse(completeResponse: ChatResponse) {
                        response.complete(completeResponse)
                    }

                    override fun onError(error: Throwable) {
                        response.completeExceptionally(error)
                    }
                },
            )

        val call =
            response
                .get(10, TimeUnit.SECONDS)
                .aiMessage()
                .toolExecutionRequests()
                .single()
        call.name() shouldBe "get_weather"
        call.arguments() shouldEqualJson """{"city":"Tallinn"}"""
    }
}
