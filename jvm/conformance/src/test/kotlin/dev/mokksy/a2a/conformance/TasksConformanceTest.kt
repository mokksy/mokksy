package dev.mokksy.a2a.conformance

import dev.mokksy.aimocks.a2a.model.Artifact
import dev.mokksy.aimocks.a2a.model.ErrorCodes
import dev.mokksy.aimocks.a2a.model.JsonRpcError
import dev.mokksy.aimocks.a2a.model.Message
import dev.mokksy.aimocks.a2a.model.Part
import dev.mokksy.aimocks.a2a.model.Role
import dev.mokksy.aimocks.a2a.model.SendMessageParams
import dev.mokksy.aimocks.a2a.model.SendMessageResult
import dev.mokksy.aimocks.a2a.model.Task
import dev.mokksy.aimocks.a2a.model.TaskState
import dev.mokksy.aimocks.a2a.model.TaskStatus
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import java.util.UUID

/** https://a2a-protocol.org/latest/specification/ : SendMessage, GetTask, CancelTask. */
internal class TasksConformanceTest : AbstractA2aConformanceTest() {
    private val joke =
        Task(
            id = "tid_12345",
            contextId = "ctx_12345",
            status = TaskStatus(TaskState.TASK_STATE_COMPLETED),
            artifacts = listOf(Artifact("art_1", listOf(Part.text("This is a joke")), name = "joke")),
        )
    private val ask = Message("m1", Role.USER, listOf(Part.text("Tell me a joke")))

    @Test
    suspend fun `SendMessage returns the stubbed task unchanged`() {
        a2aServer.sendMessage() responds {
            id = 1
            result = SendMessageResult(task = joke)
        }

        val reply = client.sendMessage(SendMessageParams(ask))

        reply.error.shouldBeNull()
        reply.result shouldBe SendMessageResult(task = joke)
    }

    @Test
    suspend fun `SendMessage returns the stubbed message unchanged`() {
        val answer = Message("m2", Role.AGENT, listOf(Part.text("Why did the chicken cross the road?")))
        a2aServer.sendMessage() responds { message(answer) }

        client.sendMessage(SendMessageParams(ask)).result shouldBe SendMessageResult(message = answer)
    }

    @Test
    suspend fun `GetTask returns the stubbed task unchanged`() {
        a2aServer.getTask() responds {
            id = 1
            result = joke
        }

        client.getTask(UUID.randomUUID().toString()).result shouldBe joke
    }

    @Test
    suspend fun `GetTask accepts historyLength`() {
        a2aServer.getTask() responds { result = joke }

        client.getTask(UUID.randomUUID().toString(), historyLength = 3).result shouldBe joke
    }

    @Test
    suspend fun `GetTask reports TaskNotFound`() {
        a2aServer.getTask() responds { error = JsonRpcError(ErrorCodes.TASK_NOT_FOUND, "Task not found") }

        val reply = client.getTask("missing")

        reply.result.shouldBeNull()
        reply.error shouldBe JsonRpcError(ErrorCodes.TASK_NOT_FOUND, "Task not found")
    }

    @Test
    suspend fun `CancelTask returns the canceled task unchanged`() {
        val canceled = joke.copy(status = TaskStatus(TaskState.TASK_STATE_CANCELED))
        a2aServer.cancelTask() responds {
            id = 1
            result = canceled
        }

        client.cancelTask(canceled.id).result shouldBe canceled
    }
}
