package dev.mokksy.client.kt.a2a

import dev.mokksy.a2a.client.DefaultA2AClient
import dev.mokksy.aimocks.a2a.model.Artifact
import dev.mokksy.aimocks.a2a.model.Message
import dev.mokksy.aimocks.a2a.model.Part
import dev.mokksy.aimocks.a2a.model.Role
import dev.mokksy.aimocks.a2a.model.SendMessageParams
import dev.mokksy.aimocks.a2a.model.StreamResponse
import dev.mokksy.aimocks.a2a.model.TaskArtifactUpdateEvent
import dev.mokksy.aimocks.a2a.model.TaskState
import dev.mokksy.aimocks.a2a.model.TaskStatus
import dev.mokksy.aimocks.a2a.model.TaskStatusUpdateEvent
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import io.ktor.client.HttpClient
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.plugins.sse.SSE
import io.ktor.serialization.kotlinx.json.json
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import org.junit.jupiter.api.Test
import kotlin.time.Duration.Companion.milliseconds

internal class StreamingTest : AbstractTest() {
    private val taskId = "task_12345"
    private val contextId = "ctx_12345"

    private fun status(state: TaskState) =
        StreamResponse.of(TaskStatusUpdateEvent(taskId, contextId, TaskStatus(state)))

    private fun chunk(
        text: String,
        append: Boolean,
        last: Boolean,
    ) = StreamResponse.of(
        TaskArtifactUpdateEvent(taskId, contextId, Artifact("art_1", listOf(Part.text(text))), append, last),
    )

    private val events =
        flow {
            emit(status(TaskState.TASK_STATE_WORKING))
            emit(chunk("Why did", append = false, last = false))
            emit(chunk(" the chicken...", append = true, last = true))
            emit(status(TaskState.TASK_STATE_COMPLETED))
        }

    @Test
    suspend fun `Should stream task events for SendStreamingMessage`() {
        // [KT-40]
        a2aServer.sendMessageStreaming() responds {
            responseFlow = events
            delayBetweenChunks = 5.milliseconds
        }

        val received =
            client
                .sendStreamingMessage(SendMessageParams(Message("m1", Role.USER, listOf(Part.text("joke")))))
                .toList()

        received shouldHaveSize 4
        received.first().statusUpdate?.status?.state shouldBe TaskState.TASK_STATE_WORKING
        received
            .mapNotNull { it.artifactUpdate }
            .joinToString("") { it.artifact.parts.single().text.orEmpty() } shouldBe "Why did the chicken..."
        received.last().statusUpdate?.status?.state shouldBe TaskState.TASK_STATE_COMPLETED
    }

    @Test
    suspend fun `Should stream through a custom HttpClient without a default URL`() {
        // [KT-40, CLIENT-20]
        a2aServer.subscribeToTask() responds { responseFlow = events }
        val httpClient =
            HttpClient {
                install(SSE)
                install(ContentNegotiation) { json() }
            }

        DefaultA2AClient(httpClient, a2aServer.baseUrl()).subscribeToTask(taskId).toList() shouldHaveSize 4
        httpClient.close()
    }

    @Test
    suspend fun `Should stream task events for SubscribeToTask`() {
        // [KT-40]
        a2aServer.subscribeToTask() responds { responseFlow = events }

        client.subscribeToTask(taskId).toList() shouldHaveSize 4
    }
}
