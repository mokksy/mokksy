package dev.mokksy.a2a.client

import dev.mokksy.a2a.models.AgentCard
import dev.mokksy.a2a.models.JsonRpcResponse
import dev.mokksy.a2a.models.SendMessageParams
import dev.mokksy.a2a.models.SendMessageResult
import dev.mokksy.a2a.models.StreamResponse
import dev.mokksy.a2a.models.Task
import dev.mokksy.a2a.models.TaskPushNotificationConfig
import io.ktor.client.HttpClient
import kotlinx.coroutines.flow.Flow

/**
 * Client for the [A2A 1.0.0](https://a2a-protocol.org/latest/specification/) JSON-RPC binding.
 *
 * ```kotlin
 * val client = A2AClientFactory.create("http://localhost:4242")
 * val reply = client.sendMessage(SendMessageParams(message))
 * ```
 */
@Suppress("TooManyFunctions")
public interface A2AClient {
    public val httpClient: HttpClient

    /** Fetches `/.well-known/agent-card.json`. */
    public suspend fun getAgentCard(): AgentCard

    /** `SendMessage`. */
    public suspend fun sendMessage(params: SendMessageParams): JsonRpcResponse<SendMessageResult>

    /** `GetTask`. */
    public suspend fun getTask(
        id: String,
        historyLength: Int? = null,
    ): JsonRpcResponse<Task>

    /** `CancelTask`. */
    public suspend fun cancelTask(id: String): JsonRpcResponse<Task>

    /** `CreateTaskPushNotificationConfig`. */
    public suspend fun createTaskPushNotificationConfig(
        config: TaskPushNotificationConfig,
    ): JsonRpcResponse<TaskPushNotificationConfig>

    /** `GetTaskPushNotificationConfig`. */
    public suspend fun getTaskPushNotificationConfig(
        taskId: String,
        id: String,
    ): JsonRpcResponse<TaskPushNotificationConfig>

    /** `GetExtendedAgentCard`. */
    public suspend fun getExtendedAgentCard(): JsonRpcResponse<AgentCard>

    /** `SendStreamingMessage`: emits each [StreamResponse] until the server closes the stream. */
    public fun sendStreamingMessage(params: SendMessageParams): Flow<StreamResponse>

    /** `SubscribeToTask`: the first event is the current task. */
    public fun subscribeToTask(id: String): Flow<StreamResponse>

    public fun close()
}
