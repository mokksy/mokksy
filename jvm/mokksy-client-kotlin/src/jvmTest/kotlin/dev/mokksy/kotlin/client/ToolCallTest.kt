package dev.mokksy.kotlin.client

import com.anthropic.client.okhttp.AnthropicOkHttpClient
import com.anthropic.models.messages.ContentBlockParam
import com.anthropic.models.messages.MessageCreateParams
import com.anthropic.models.messages.ToolResultBlockParam
import com.openai.errors.BadRequestException
import com.openai.models.ChatModel
import com.openai.models.chat.completions.ChatCompletion
import com.openai.models.chat.completions.ChatCompletionCreateParams
import com.openai.models.chat.completions.ChatCompletionToolMessageParam
import com.openai.models.responses.ResponseCreateParams
import com.openai.models.responses.ResponseInputItem
import dev.langchain4j.data.message.ToolExecutionResultMessage
import dev.langchain4j.model.chat.response.ChatResponse
import dev.langchain4j.model.chat.response.StreamingChatResponseHandler
import dev.langchain4j.model.ollama.OllamaChatModel
import dev.langchain4j.model.ollama.OllamaStreamingChatModel
import io.kotest.assertions.json.shouldEqualJson
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

internal class ToolCallTest : AbstractOpenaiTest() {
    @Test
    suspend fun `should match an OpenAI chat tool result`() {
        // [CLIENT-67]
        val model = "results-$modelName"
        mokksy.openai().chat().model(model).toolResultContains("sunny").replyText("It is sunny")
        val result = ChatCompletionToolMessageParam.builder().toolCallId("c1").content("sunny").build()

        val completion =
            client.chat().completions().create(
                ChatCompletionCreateParams
                    .builder()
                    .model(ChatModel.of(model))
                    .addMessage(result)
                    .build(),
            )

        completion.choicesOrThrow().first().messageOrThrow().content().get() shouldBe "It is sunny"
    }

    @Test
    suspend fun `should match an OpenAI Responses tool result`() {
        // [CLIENT-67]
        val model = "results-$modelName"
        mokksy.openai().responses().model(model).toolResultContains("sunny").replyText("It is sunny")
        val result =
            ResponseInputItem.FunctionCallOutput
                .builder()
                .callId("c1")
                .output("sunny")
                .build()

        val response =
            client.responses().create(
                ResponseCreateParams
                    .builder()
                    .model(model)
                    .inputOfResponse(listOf(ResponseInputItem.ofFunctionCallOutput(result)))
                    .build(),
            )

        val message = response.outputOrThrow().first().asMessage()
        message.contentOrThrow().first().asOutputText().textOrThrow() shouldBe "It is sunny"
    }

    @Test
    suspend fun `should let a Responses error win against an equally specific reply`() {
        // [CLIENT-36]
        val model = "error-$modelName"
        mokksy.openai().responses().model(model).replyText("fine")
        mokksy.openai().responses().model(model).replyError(400, "{}", "application/json")

        shouldThrow<BadRequestException> {
            client.responses().create(
                ResponseCreateParams
                    .builder()
                    .model(model)
                    .input("hi")
                    .build(),
            )
        }
    }

    @Test
    suspend fun `should match an Anthropic tool result`() {
        // [CLIENT-67]
        val model = "claude-$modelName"
        mokksy.anthropic().messages().model(model).toolResultContains("sunny").replyText("It is sunny")
        val anthropic = AnthropicOkHttpClient.builder().apiKey("x").baseUrl(mokksy.baseUrl()).build()
        val result = ToolResultBlockParam.builder().toolUseId("t1").content("sunny").build()

        val message =
            anthropic.messages().create(
                MessageCreateParams
                    .builder()
                    .model(model)
                    .maxTokens(64)
                    .addUserMessageOfContentBlockParams(listOf(ContentBlockParam.ofToolResult(result)))
                    .build(),
            )

        message.content().first().asText().text() shouldBe "It is sunny"
    }

    @Test
    suspend fun `should match an Ollama tool result sent by LangChain4j`() {
        // [CLIENT-67]
        val model = "llama-$modelName"
        mokksy
            .ollama()
            .chat()
            .model(model)
            // LangChain4j sends no `tool_name`, so `toolResult(name)` cannot match it
            .toolResultContains("sunny")
            .replyText("It is sunny")

        val response =
            OllamaChatModel
                .builder()
                .baseUrl(mokksy.baseUrl())
                .modelName(model)
                .build()
                .chat(ToolExecutionResultMessage.from("c1", "get_weather", "sunny"))

        response.aiMessage().text() shouldBe "It is sunny"
    }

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
