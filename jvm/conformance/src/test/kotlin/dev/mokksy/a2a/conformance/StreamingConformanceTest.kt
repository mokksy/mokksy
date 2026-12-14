package dev.mokksy.a2a.conformance

import dev.mokksy.a2a.models.Artifact
import dev.mokksy.a2a.models.Message
import dev.mokksy.a2a.models.Part
import dev.mokksy.a2a.models.Role
import dev.mokksy.a2a.models.SendMessageParams
import dev.mokksy.a2a.models.StreamResponse
import dev.mokksy.a2a.models.TaskArtifactUpdateEvent
import dev.mokksy.a2a.models.TaskState
import dev.mokksy.a2a.models.TaskStatus
import dev.mokksy.a2a.models.TaskStatusUpdateEvent
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import org.junit.jupiter.api.Test
import kotlin.time.Duration.Companion.milliseconds

/** https://a2a-protocol.org/latest/specification/ : SendStreamingMessage and SubscribeToTask. */
internal class StreamingConformanceTest : AbstractA2aConformanceTest() {
    private val taskId = "task_12345"
    private val contextId = "ctx_12345"

    private fun status(state: TaskState) =
        StreamResponse.of(TaskStatusUpdateEvent(taskId, contextId, TaskStatus(state)))

    private fun chunk(text: String, append: Boolean, last: Boolean) =
        StreamResponse.of(
            TaskArtifactUpdateEvent(
                taskId,
                contextId,
                Artifact("art_1", listOf(Part.text(text)), name = "joke"),
                append,
                last,
            ),
        )

    private val events =
        listOf(
            status(TaskState.TASK_STATE_WORKING),
            chunk("This", append = false, last = false),
            chunk(" is", append = true, last = false),
            chunk(" a", append = true, last = false),
            chunk(" joke!", append = true, last = true),
            status(TaskState.TASK_STATE_COMPLETED),
        )

    @Test
    suspend fun `SendStreamingMessage delivers every event in order`() {
        a2aServer.sendMessageStreaming() responds {
            responseFlow = flow { events.forEach { emit(it) } }
            delayBetweenChunks = 20.milliseconds
        }

        val received =
            client.sendStreamingMessage(SendMessageParams(Message("m1", Role.USER, listOf(Part.text("joke"))))).toList()

        received shouldBe events
    }

    @Test
    suspend fun `SubscribeToTask delivers every event in order`() {
        a2aServer.subscribeToTask() responds { responseFlow = flow { events.forEach { emit(it) } } }

        client.subscribeToTask(taskId).toList() shouldBe events
    }
}
