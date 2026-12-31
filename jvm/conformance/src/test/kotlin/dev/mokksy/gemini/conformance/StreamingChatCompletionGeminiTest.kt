package dev.mokksy.gemini.conformance

import io.kotest.assertions.assertSoftly
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.comparables.shouldBeGreaterThanOrEqualTo
import org.junit.jupiter.api.Test
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.measureTimedValue

/**
 * Some examples:
 * - [Streaming_REST.ipynb](https://github.com/google-gemini/cookbook/blob/main/quickstarts/rest/Streaming_REST.ipynb)
 */
internal class StreamingChatCompletionGeminiTest : AbstractGeminiTest() {
    @Test
    suspend fun `Should respond with stream to generateContentStream`() {
        val systemMessage = "You are a helpful pirate."
        val initialDelay = 60.milliseconds
        val gap = 40.milliseconds
        val tokens = listOf("Ahoy", " there,", " matey!", " Hello!")
        vertex.generateContent {
                model = modelName
                temperature = temperatureValue
                seed = seedValue.toLong()
                topK = topKValue.toDouble()
                topP = topPValue
                maxOutputTokens = maxCompletionTokensValue
                systemMessageContains(systemMessage)
                userMessageContains("Just say 'Hello!'")
            } replyStream {
            // A pre-registered stub cannot replay timing inside a flow, so the gap becomes a uniform chunk delay.
            chunks = tokens
            delay = initialDelay
            chunkDelay = gap
        }

        val timedValue =
            measureTimedValue {
                client.models
                    .generateContentStream(
                        modelName,
                        "Just say 'Hello!'",
                        generateContentConfig(systemMessage)
                            .build(),
                    ).toList()
            }

        val expectedMinDuration = initialDelay + gap * (tokens.size - 1)
        assertSoftly(timedValue) {
            val chunkTexts = value.mapNotNull { chunk -> chunk.text() }
            chunkTexts shouldContainExactly listOf("Ahoy", " there,", " matey!", " Hello!", "")
            duration shouldBeGreaterThanOrEqualTo expectedMinDuration
        }
    }
}
