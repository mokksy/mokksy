package dev.mokksy.kotlin.client.anthropic

import com.anthropic.core.JsonValue
import com.anthropic.models.messages.MessageCreateParams
import com.anthropic.models.messages.Metadata
import dev.mokksy.kotlin.client.responds
import io.kotest.matchers.shouldBe
import kotlin.jvm.optionals.getOrNull
import org.junit.jupiter.api.Test
import kotlin.time.Duration.Companion.milliseconds

internal class AnthropicSdkMessagesTest : AbstractAnthropicTest() {
    @Test
    suspend fun `Should respond with a message`() {
        // [CLIENT-27]
        val messageIdValue = "msg_" + System.currentTimeMillis()

        mokksy.anthropic().messages {
            temperature = temperatureValue
            model = modelName
            maxOutputTokens = maxTokensValue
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
            MessageCreateParams
                .builder()
                .model(modelName)
                .putAdditionalBodyProperty("top_p", JsonValue.from(0.42))
                .putAdditionalBodyProperty("top_k", JsonValue.from(100500))
                .putAdditionalBodyProperty("temperature", JsonValue.from(temperatureValue))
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
