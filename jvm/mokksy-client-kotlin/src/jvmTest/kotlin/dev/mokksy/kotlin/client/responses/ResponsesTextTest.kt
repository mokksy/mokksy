package dev.mokksy.kotlin.client.responses

import com.openai.models.responses.ResponseCreateParams
import io.kotest.matchers.comparables.shouldBeGreaterThan
import io.kotest.matchers.shouldBe
import dev.mokksy.kotlin.client.openai.responds
import dev.mokksy.kotlin.client.openai.respondsStream
import org.junit.jupiter.api.Test
import kotlin.jvm.optionals.getOrNull
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.measureTimedValue

internal class ResponsesTextTest : AbstractOpenaiResponsesTest() {
    @Test
    suspend fun `Should respond to Responses`() {
        // [CLIENT-27]
        val instructions = "Please be ultra-brief in your response."
        val expectedInstructions = "be ultra-brief"
        val userInput = "How to start business?"
        openai.responses {
            temperature = temperatureValue
            model = modelName
            maxOutputTokens = maxCompletionTokensValue
            systemMessageContains(expectedInstructions)
            userMessageContains(userInput)
        } responds {
            text = "Find. Create. Sell."
            delay = 200.milliseconds
        }

        val params =
            createResponseCreateRequestParams(instructions, userInput)

        val timedValue =
            measureTimedValue {
                client
                    .responses()
                    .create(params)
            }

        timedValue.duration shouldBeGreaterThan 200.milliseconds
        val response = timedValue.value

        val message = response.outputOrThrow().first().asMessage()
        logger.info { "Response message: $message" }
        message
            .contentOrThrow()
            .first()
            .asOutputText()
            .textOrThrow() shouldBe "Find. Create. Sell."

        verifyResponse(response)
    }

    @Test
    suspend fun `should stream with the DSL`() {
        // [CLIENT-68]
        val userInput = "Count $seedValue"
        openai.responses {
            model = modelName
            topP = 0.9
            userMessageContains(userInput)
        } respondsStream {
            chunks = listOf("1", "2")
            delayBetweenChunks = 5.milliseconds
        }

        openai.responses {
            model = modelName
            userMessageContains(userInput)
        } respondsStream { chunks = listOf("other") }

        streamedDeltas(userInput, topP = 0.9) shouldBe listOf("1", "2")
        streamedDeltas(userInput, topP = 0.1) shouldBe listOf("other")
    }

    private fun streamedDeltas(
        userInput: String,
        topP: Double,
    ): List<String> {
        val params =
            ResponseCreateParams
                .builder()
                .model(modelName)
                .topP(topP)
                .input(userInput)
                .build()
        return client.responses().createStreaming(params).use { stream ->
            stream
                .stream()
                .toList()
                .mapNotNull { it.outputTextDelta().getOrNull()?.deltaOrThrow() }
        }
    }

    private fun createResponseCreateRequestParams(
        instructions: String,
        userInput: String,
    ): ResponseCreateParams {
        val params =
            ResponseCreateParams
                .builder()
                .temperature(temperatureValue)
                .maxOutputTokens(maxCompletionTokensValue)
                .model(modelName)
                .instructions(instructions)
                .input(userInput)
                .build()
        return params
    }
}
