package dev.mokksy.kotlin.client.anthropic

import com.anthropic.core.JsonValue
import com.anthropic.models.messages.MessageCreateParams
import com.anthropic.models.messages.Metadata
import dev.mokksy.kotlin.client.respondsStream
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.flow
import org.junit.jupiter.api.Test
import kotlin.time.Duration.Companion.milliseconds

internal class AnthropicSdkStreamingMessagesTest : AbstractAnthropicTest() {
    @Test
    suspend fun `Should respond to Streaming Messages Completion with chunk list`() {
        // [CLIENT-27]
        val tokens = listOf("All", " we", " need", " is", " Love")
        mokksy.anthropic().messages {
            temperature = temperatureValue
            model = modelName
            userId = userIdValue
            systemMessageContains("You are a person from 60s $seedValue")
            userMessageContains("do all need")
        } respondsStream {
            responseChunks = tokens
            delay = 50.milliseconds
            delayBetweenChunks = 10.milliseconds
            finishReason = "end_turn"
        }

        verifyStreamingCall(tokens)
    }

    @Test
    suspend fun `Should respond to Streaming Chat Completion with Flow`() {
        // [KT-32, CLIENT-27]
        var emitted = 0
        val tokens =
            listOf(
                "What",
                " we",
                " need",
                " is",
                " a",
                " revolution",
                " of",
                " love,",
                " $seedValue,",
                " understanding,",
                " and",
                " social",
                " change.",
                " ✌️☮️🪷",
            )
        mokksy.anthropic().messages {
            temperature = temperatureValue
            model = modelName
            userId = userIdValue
            systemMessageContains(seedValue)
        } respondsStream {
            responseFlow =
                flow {
                    tokens.forEach {
                        emitted++
                        emit(it)
                    }
                }.buffer(Channel.UNLIMITED)
            delay = 60.milliseconds
            delayBetweenChunks = 10.milliseconds
            finishReason = "end_turn"
        }

        emitted shouldBe tokens.size
        verifyStreamingCall(tokens)
    }

    private fun verifyStreamingCall(tokens: List<String>) {
        val params =
            MessageCreateParams
                .builder()
                .putAdditionalBodyProperty("temperature", JsonValue.from(temperatureValue))
                .maxTokens(maxTokensValue)
                .metadata(Metadata.builder().userId(userIdValue).build())
                .system("You are a person from 60s $seedValue")
                .addUserMessage("What do all need?")
                .model(modelName)
                .build()

        val buffer = mutableListOf<String>()
        client
            .messages()
            .createStreaming(params)
            .use { streamResponse ->
                streamResponse
                    .stream()
                    .peek { chunk ->
                        logger.trace { "✅ $chunk" }
                    }.filter { it.isContentBlockDelta() }
                    .forEachOrdered { chunk ->
                        chunk
                            .asContentBlockDelta()
                            .delta()
                            .asText()
                            .text()
                            .let(buffer::add)
                    }
            }

        logger.info { buffer.joinToString("") }
        buffer shouldContainExactly tokens
    }
}
