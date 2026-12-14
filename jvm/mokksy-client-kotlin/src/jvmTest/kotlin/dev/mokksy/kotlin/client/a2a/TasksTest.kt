package dev.mokksy.kotlin.client.a2a

import dev.mokksy.a2a.models.ErrorCodes
import dev.mokksy.a2a.models.JsonRpcError
import dev.mokksy.a2a.models.Message
import dev.mokksy.a2a.models.Part
import dev.mokksy.a2a.models.Role
import dev.mokksy.a2a.models.SendMessageParams
import dev.mokksy.a2a.models.TaskState
import dev.mokksy.a2a.models.artifact
import dev.mokksy.a2a.models.textPart
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

internal class TasksTest : AbstractTest() {
    private val userMessage = Message("m1", Role.USER, listOf(Part.text("Tell me a joke")))

    @Test
    suspend fun `Should send message and receive a task`() {
        // [KT-40, CLIENT-20]
        a2aServer.sendMessage() responds {
            id = 1
            task {
                id = "tid_12345"
                contextId = "ctx_12345"
                status { state = TaskState.TASK_STATE_COMPLETED }
                artifacts += artifact {
                    name = "joke"
                    parts += textPart { text = "This is a joke" }
                }
            }
        }

        val reply = client.sendMessage(SendMessageParams(userMessage))

        reply.error.shouldBeNull()
        val task = reply.result?.task
        task?.id shouldBe "tid_12345"
        task?.status?.state shouldBe TaskState.TASK_STATE_COMPLETED
        task?.artifacts?.single()?.parts?.single()?.text shouldBe "This is a joke"
    }

    @Test
    suspend fun `Should send message and receive a message`() {
        // [KT-40, CLIENT-20]
        a2aServer.sendMessage() responds {
            message(Message("m2", Role.AGENT, listOf(Part.text("Why did the chicken cross the road?"))))
        }

        val reply = client.sendMessage(SendMessageParams(userMessage))

        reply.result?.message?.parts?.single()?.text shouldBe "Why did the chicken cross the road?"
        reply.result?.task.shouldBeNull()
    }

    @Test
    suspend fun `Should get task`() {
        // [KT-40, CLIENT-20]
        a2aServer.getTask() responds {
            result {
                id = "tid_1"
                contextId = "ctx_1"
                status { state = TaskState.TASK_STATE_WORKING }
            }
        }

        client.getTask("tid_1", historyLength = 2).result?.status?.state shouldBe TaskState.TASK_STATE_WORKING
    }

    @Test
    suspend fun `Should report task not found`() {
        // [KT-43, CLIENT-20]
        a2aServer.getTask() responds {
            error = JsonRpcError(ErrorCodes.TASK_NOT_FOUND, "Task not found")
        }

        val reply = client.getTask("missing")

        reply.result.shouldBeNull()
        reply.error?.code shouldBe ErrorCodes.TASK_NOT_FOUND
    }

    @Test
    suspend fun `Should cancel task`() {
        // [KT-40, CLIENT-20]
        a2aServer.cancelTask() responds {
            result {
                id = "tid_2"
                contextId = "ctx_2"
                status { state = TaskState.TASK_STATE_CANCELED }
            }
        }

        client.cancelTask("tid_2").result?.status?.state shouldBe TaskState.TASK_STATE_CANCELED
    }
}
