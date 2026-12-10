package dev.mokksy.a2a.client

import dev.mokksy.aimocks.a2a.model.AgentCard
import dev.mokksy.aimocks.a2a.model.GetTaskParams
import dev.mokksy.aimocks.a2a.model.JsonRpcRequest
import dev.mokksy.aimocks.a2a.model.JsonRpcResponse
import dev.mokksy.aimocks.a2a.model.Methods
import dev.mokksy.aimocks.a2a.model.PushConfigIdParams
import dev.mokksy.aimocks.a2a.model.SendMessageParams
import dev.mokksy.aimocks.a2a.model.SendMessageResult
import dev.mokksy.aimocks.a2a.model.StreamResponse
import dev.mokksy.aimocks.a2a.model.Task
import dev.mokksy.aimocks.a2a.model.TaskIdParams
import dev.mokksy.aimocks.a2a.model.TaskPushNotificationConfig
import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.plugins.sse.sse
import io.ktor.client.request.HttpRequestBuilder
import io.ktor.client.request.get
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.request.url
import io.ktor.http.ContentType
import io.ktor.http.HttpMethod
import io.ktor.http.contentType
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid

/** Default [A2AClient] over Ktor; [requestConfigurer] is applied to every request. */
@Suppress("TooManyFunctions")
public open class DefaultA2AClient(
    override val httpClient: HttpClient,
    private val baseUrl: String,
    private val json: Json =
        Json {
            ignoreUnknownKeys = true
            isLenient = true
        },
    private val requestConfigurer: HttpRequestBuilder.() -> Unit = { },
) : A2AClient {
    @OptIn(ExperimentalUuidApi::class)
    protected open fun generateRequestId(): String = "req-${Uuid.random().toHexString()}"

    override suspend fun getAgentCard(): AgentCard =
        httpClient
            .get("$baseUrl/.well-known/agent-card.json") { requestConfigurer() }
            .body()

    override suspend fun sendMessage(params: SendMessageParams): JsonRpcResponse<SendMessageResult> =
        rpc(Methods.SEND_MESSAGE, params)

    override suspend fun getTask(
        id: String,
        historyLength: Int?,
    ): JsonRpcResponse<Task> = rpc(Methods.GET_TASK, GetTaskParams(id, historyLength))

    override suspend fun cancelTask(id: String): JsonRpcResponse<Task> = rpc(Methods.CANCEL_TASK, TaskIdParams(id))

    override suspend fun createTaskPushNotificationConfig(
        config: TaskPushNotificationConfig,
    ): JsonRpcResponse<TaskPushNotificationConfig> = rpc(Methods.CREATE_PUSH_CONFIG, config)

    override suspend fun getTaskPushNotificationConfig(
        taskId: String,
        id: String,
    ): JsonRpcResponse<TaskPushNotificationConfig> = rpc(Methods.GET_PUSH_CONFIG, PushConfigIdParams(taskId, id))

    override suspend fun getExtendedAgentCard(): JsonRpcResponse<AgentCard> =
        rpc(Methods.GET_EXTENDED_AGENT_CARD, params = null as Unit?)

    override fun sendStreamingMessage(params: SendMessageParams): Flow<StreamResponse> =
        stream(Methods.SEND_STREAMING_MESSAGE, params)

    override fun subscribeToTask(id: String): Flow<StreamResponse> = stream(Methods.SUBSCRIBE_TO_TASK, TaskIdParams(id))

    override fun close() {
        httpClient.close()
    }

    private suspend inline fun <reified P, reified R> rpc(
        method: String,
        params: P?,
    ): JsonRpcResponse<R> =
        httpClient
            .post(baseUrl) {
                contentType(ContentType.Application.Json)
                setBody(JsonRpcRequest(method, params, JsonPrimitive(generateRequestId())))
                requestConfigurer()
            }.body()

    private inline fun <reified P> stream(
        method: String,
        params: P,
    ): Flow<StreamResponse> =
        channelFlow {
            httpClient.sse(
                request = {
                    url(baseUrl)
                    this.method = HttpMethod.Post
                    contentType(ContentType.Application.Json)
                    setBody(JsonRpcRequest(method, params, JsonPrimitive(generateRequestId())))
                    requestConfigurer()
                },
            ) {
                incoming.collect { event ->
                    event.data?.let { data ->
                        val reply = json.decodeFromString<JsonRpcResponse<StreamResponse>>(data)
                        reply.error?.let { error("A2A error ${it.code}: ${it.message}") }
                        reply.result?.let { send(it) }
                    }
                }
            }
        }
}
