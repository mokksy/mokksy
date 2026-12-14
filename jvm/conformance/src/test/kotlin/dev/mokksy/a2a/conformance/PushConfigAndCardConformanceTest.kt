package dev.mokksy.a2a.conformance

import dev.mokksy.a2a.models.AgentCapabilities
import dev.mokksy.a2a.models.AgentCard
import dev.mokksy.a2a.models.AgentInterface
import dev.mokksy.a2a.models.AgentProvider
import dev.mokksy.a2a.models.AgentSkill
import dev.mokksy.a2a.models.TaskPushNotificationConfig
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

/** https://a2a-protocol.org/latest/specification/ : push notification configs and agent cards. */
internal class PushConfigAndCardConformanceTest : AbstractA2aConformanceTest() {
    private val config = TaskPushNotificationConfig("task_12345", "https://example.com/callback", "cfg_1", "abc.def.jk")

    private val card
        get() =
            AgentCard(
                name = "Joker",
                description = "Tells jokes",
                version = "1.2.3",
                supportedInterfaces = listOf(AgentInterface(a2aServer.baseUrl())),
                capabilities = AgentCapabilities(streaming = true, pushNotifications = false),
                defaultInputModes = listOf("text"),
                defaultOutputModes = listOf("text"),
                skills = listOf(AgentSkill("joke", "Joke", "Tells a joke", listOf("fun"))),
                provider = AgentProvider("Mokksy", "https://mokksy.dev"),
                documentationUrl = "https://mokksy.dev/docs",
            )

    @Test
    suspend fun `CreateTaskPushNotificationConfig echoes the stubbed config`() {
        a2aServer.createTaskPushNotificationConfig() responds { id = 1; result = config }

        client.createTaskPushNotificationConfig(config).result shouldBe config
    }

    @Test
    suspend fun `GetTaskPushNotificationConfig returns the stubbed config`() {
        a2aServer.getTaskPushNotificationConfig() responds { result = config }

        client.getTaskPushNotificationConfig(config.taskId, "cfg_1").result shouldBe config
    }

    @Test
    suspend fun `agent card is served unchanged`() {
        a2aServer.agentCard() responds { card = this@PushConfigAndCardConformanceTest.card }

        client.getAgentCard() shouldBe card
    }

    @Test
    suspend fun `extended agent card is served unchanged`() {
        a2aServer.getExtendedAgentCard() responds { card = this@PushConfigAndCardConformanceTest.card }

        client.getExtendedAgentCard().result shouldBe card
    }
}
