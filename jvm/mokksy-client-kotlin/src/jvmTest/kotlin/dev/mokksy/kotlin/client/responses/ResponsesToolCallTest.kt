package dev.mokksy.kotlin.client.responses

import com.openai.helpers.ResponseAccumulator
import com.openai.models.responses.Response
import com.openai.models.responses.ResponseCreateParams
import io.kotest.assertions.json.shouldEqualJson
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import kotlin.jvm.optionals.getOrNull

internal class ResponsesToolCallTest : AbstractOpenaiResponsesTest() {
    private val arguments = """{"city":"Tallinn"}"""

    @Test
    suspend fun `should reply with a tool call`() {
        // [SRV-85, CLIENT-24]
        val question = "weather buffered $seedValue"
        mokksy
            .openai()
            .responses()
            .model(modelName)
            .userMessageContains(question)
            .toolCall("get_weather", arguments)
            .replyToolCalls()

        verifyCall(client.responses().create(params(question)))
    }

    @Test
    suspend fun `should stream text followed by a tool call`() {
        // [SRV-79, SRV-85, CLIENT-24]
        val question = "weather streamed $seedValue"
        mokksy
            .openai()
            .responses()
            .model(modelName)
            .userMessageContains(question)
            .toolCall("get_weather", arguments)
            .replyStream(listOf("Check", "ing"))

        val accumulator = ResponseAccumulator.create()
        client.responses().createStreaming(params(question)).use { stream ->
            stream.stream().forEach { accumulator.accumulate(it) }
        }

        val response = accumulator.response()
        response
            .outputOrThrow()
            .first()
            .asMessage()
            .contentOrThrow()
            .first()
            .asOutputText()
            .textOrThrow() shouldBe "Checking"
        verifyCall(response)
    }

    @Test
    suspend fun `should require a tool call to reply with tool calls`() {
        // [CLIENT-24]
        shouldThrow<IllegalStateException> { mokksy.openai().responses().replyToolCalls() }
    }

    private fun params(question: String) =
        ResponseCreateParams
            .builder()
            .model(modelName)
            .input(question)
            .build()

    private fun verifyCall(response: Response) {
        val call = response.outputOrThrow().firstNotNullOf { it.functionCall().getOrNull() }
        call.nameOrThrow() shouldBe "get_weather"
        call.argumentsOrThrow() shouldEqualJson arguments
    }
}
