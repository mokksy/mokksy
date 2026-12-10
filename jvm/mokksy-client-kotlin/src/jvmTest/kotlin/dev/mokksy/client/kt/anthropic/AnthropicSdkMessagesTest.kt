package dev.mokksy.client.kt.anthropic

import com.anthropic.models.messages.MessageCreateParams
import com.anthropic.models.messages.Metadata
import dev.mokksy.client.kt.anthropic.messages
import dev.mokksy.client.kt.mokksy
import dev.mokksy.client.kt.responds
import dev.mokksy.client.kt.respondsStream
import io.kotest.matchers.shouldBe
import kotlin.jvm.optionals.getOrNull
import org.junit.jupiter.api.Test
import kotlin.time.Duration.Companion.milliseconds

internal class AnthropicSdkMessagesTest : AbstractAnthropicTest() {
    @Test
    suspend fun `Should respond with a message`() {
        val messageIdValue = "msg_" + System.currentTimeMillis()

        mokksy.anthropic().messages {
            temperature = temperatureValue
            model = modelName
            maxTokens = maxTokensValue
            userId = userIdValue
            topP = 0.42
            topK = 100500
            systemMessageContains("You are witch $seedValue")
            userMessageContains("say 'He-he!'")
        } responds {
            messageId = messageIdValue
            assistantContent = "He-he!"
            delay = 50.milliseconds
        }

        val params =
            @Suppress("DEPRECATION")
            MessageCreateParams
                .builder()
                .model(modelName)
                .topP(0.42)
                .topK(100500)
                .temperature(temperatureValue)
                .maxTokens(maxTokensValue)
                .metadata(Metadata.builder().userId(userIdValue).build())
                .system("You are witch $seedValue")
                .addUserMessage("Just say 'He-he!' and nothing else")
                .model(modelName)
                .build()

        println("params = $params")

        val result =
            client
                .messages()
                .create(params)

        val message = result.validate()

        message.id() shouldBe messageIdValue
        val text =
            message
                .content()
                .mapNotNull { it.text().getOrNull() }
                .map { it.text() }
                .first()

        text shouldBe "He-he!"
    }
}
