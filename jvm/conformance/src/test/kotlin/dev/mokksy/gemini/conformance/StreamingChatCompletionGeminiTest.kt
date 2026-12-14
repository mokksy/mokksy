package dev.mokksy.gemini.conformance

import io.kotest.assertions.assertSoftly
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.comparables.shouldBeGreaterThanOrEqualTo
import dev.mokksy.kotlin.client.gemini.responds
import dev.mokksy.kotlin.client.gemini.respondsStream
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
        val delayBetweenChunks = 40.milliseconds
        val tokens = listOf("Ahoy", " there,", " matey!", " Hello!")
        gemini
            .stream(vertexPath("streamGenerateContent"))
            .temperature(temperatureValue)
            .maxOutputTokens(maxCompletionTokensValue)
            .seed(seedValue.toLong())
            .systemMessageContains(systemMessage)
            .topK(topKValue.toDouble())
            .topP(topPValue)
            .userMessageContains("Just say 'Hello!'") respondsStream {
            // A pre-registered stub cannot replay timing inside a flow, so the gap becomes a uniform chunk delay.
            responseChunks = tokens
            delay = initialDelay
            this.delayBetweenChunks = delayBetweenChunks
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

        val expectedMinDuration = initialDelay + delayBetweenChunks * (tokens.size - 1)
        assertSoftly(timedValue) {
            val chunkTexts = value.mapNotNull { chunk -> chunk.text() }
            chunkTexts shouldContainExactly listOf("Ahoy", " there,", " matey!", " Hello!", "")
            duration shouldBeGreaterThanOrEqualTo expectedMinDuration
        }
    }
}
