package dev.mokksy.kotlin.client

import dev.mokksy.kotlin.client.a2a.A2aMock
import dev.mokksy.kotlin.client.ollama.responds
import dev.mokksy.kotlin.client.ollama.respondsStream
import io.kotest.assertions.throwables.shouldThrow
import kotlin.random.Random
import org.junit.jupiter.api.Test

internal class ReplyBlocksTest {
    private fun ollama() = mokksy.ollama().chat().model("llama-${Random.nextInt(100000)}")

    @Test
    suspend fun `Ollama replies reject finishReason and messageId`() {
        // [KT-33]
        shouldThrow<IllegalArgumentException> { ollama() responds { finishReason = "stop" } }
        shouldThrow<IllegalArgumentException> { ollama() responds { messageId = "id" } }
        shouldThrow<IllegalArgumentException> { ollama() respondsStream { finishReason = "stop" } }
        shouldThrow<IllegalArgumentException> { ollama() respondsStream { messageId = "id" } }
    }

    @Test
    suspend fun `reply blocks without their result, flow or card are rejected`() {
        // [KT-44]
        val a2a = A2aMock(mokksy)
        shouldThrow<IllegalArgumentException> { a2a.getTask() responds {} }
        shouldThrow<IllegalArgumentException> { a2a.sendMessage() responds {} }
        shouldThrow<IllegalArgumentException> { a2a.createTaskPushNotificationConfig() responds {} }
        shouldThrow<IllegalArgumentException> { a2a.sendMessageStreaming() responds {} }
        shouldThrow<IllegalArgumentException> { a2a.agentCard() responds {} }
        shouldThrow<IllegalArgumentException> { a2a.getExtendedAgentCard() responds {} }
    }
}
