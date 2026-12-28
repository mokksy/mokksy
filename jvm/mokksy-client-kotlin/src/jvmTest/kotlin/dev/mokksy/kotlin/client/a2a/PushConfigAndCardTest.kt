package dev.mokksy.kotlin.client.a2a

import dev.mokksy.a2a.models.TaskPushNotificationConfig
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

internal class PushConfigAndCardTest : AbstractTest() {
    @Test
    suspend fun `Should create push notification config`() {
        // [KT-40, CLIENT-20]
        a2aServer.createTaskPushNotificationConfig() responds {
            result {
                taskId = "tid_1"
                id = "cfg_1"
                url = "https://example.com/hook"
            }
        }

        val reply =
            client.createTaskPushNotificationConfig(
                TaskPushNotificationConfig("tid_1", "https://example.com/hook"),
            )

        reply.result?.id shouldBe "cfg_1"
    }

    @Test
    suspend fun `Should get push notification config`() {
        // [KT-40, CLIENT-20]
        a2aServer.getTaskPushNotificationConfig() responds {
            result {
                taskId = "tid_1"
                id = "cfg_1"
                url = "https://example.com/hook"
                token = "secret"
            }
        }

        client.getTaskPushNotificationConfig("tid_1", "cfg_1").result?.token shouldBe "secret"
    }

    @Test
    suspend fun `Should serve the agent card`() {
        // [KT-40, CLIENT-25, CLIENT-20]
        a2aServer.agentCard() responds {
            card {
                name = "Joker"
                description = "Tells jokes"
                url = a2aServer.baseUrl()
                streaming = true
                skill("joke", "Joke", "Tells a joke", "fun")
            }
        }

        val card = client.getAgentCard()

        card.name shouldBe "Joker"
        card.supportedInterfaces.single().protocolBinding shouldBe "JSONRPC"
        card.capabilities.streaming shouldBe true
        card.skills.single().id shouldBe "joke"
    }

    @Test
    suspend fun `Should serve the extended agent card`() {
        // [KT-40, CLIENT-20]
        a2aServer.getExtendedAgentCard() responds {
            card {
                name = "Joker Pro"
                description = "Extended"
                url = a2aServer.baseUrl()
            }
        }

        client.getExtendedAgentCard().result?.name shouldBe "Joker Pro"
    }
}
