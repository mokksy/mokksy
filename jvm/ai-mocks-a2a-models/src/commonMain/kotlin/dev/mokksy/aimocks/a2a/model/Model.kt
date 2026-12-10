package dev.mokksy.aimocks.a2a.model

import kotlin.jvm.JvmStatic
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

// A2A 1.0.0 data model (JSON-RPC binding): https://a2a-protocol.org/latest/specification/
// Enums use the wire names; there is no `kind` discriminator, a Part is "exactly one of text/raw/url/data".

@Serializable
public enum class Role {
    @SerialName("ROLE_USER")
    USER,

    @SerialName("ROLE_AGENT")
    AGENT,
}

@Serializable
@Suppress("EnumNaming") // wire names
public enum class TaskState {
    TASK_STATE_SUBMITTED,
    TASK_STATE_WORKING,
    TASK_STATE_COMPLETED,
    TASK_STATE_FAILED,
    TASK_STATE_CANCELED,
    TASK_STATE_INPUT_REQUIRED,
    TASK_STATE_REJECTED,
    TASK_STATE_AUTH_REQUIRED,
}

/** One of [text], [raw] (base64), [url] or [data]. */
@Serializable
public data class Part(
    val text: String? = null,
    val raw: String? = null,
    val url: String? = null,
    val data: JsonElement? = null,
    val filename: String? = null,
    val mediaType: String? = null,
    val metadata: JsonObject? = null,
) {
    init {
        require(listOfNotNull(text, raw, url, data).size == 1) { "A Part holds exactly one of text, raw, url, data" }
    }

    public companion object {
        @JvmStatic
        public fun text(text: String): Part = Part(text = text)
    }
}

@Serializable
public data class Message(
    val messageId: String,
    val role: Role,
    val parts: List<Part>,
    val contextId: String? = null,
    val taskId: String? = null,
    val metadata: JsonObject? = null,
    val extensions: List<String>? = null,
    val referenceTaskIds: List<String>? = null,
)

@Serializable
public data class TaskStatus(
    val state: TaskState,
    val message: Message? = null,
    /** RFC 3339 timestamp. */
    val timestamp: String? = null,
)

@Serializable
public data class Artifact(
    val artifactId: String,
    val parts: List<Part>,
    val name: String? = null,
    val description: String? = null,
    val metadata: JsonObject? = null,
    val extensions: List<String>? = null,
)

@Serializable
public data class Task(
    val id: String,
    val contextId: String,
    val status: TaskStatus,
    val artifacts: List<Artifact>? = null,
    val history: List<Message>? = null,
    val metadata: JsonObject? = null,
)

@Serializable
public data class TaskStatusUpdateEvent(
    val taskId: String,
    val contextId: String,
    val status: TaskStatus,
    val metadata: JsonObject? = null,
)

@Serializable
public data class TaskArtifactUpdateEvent(
    val taskId: String,
    val contextId: String,
    val artifact: Artifact,
    val append: Boolean? = null,
    val lastChunk: Boolean? = null,
    val metadata: JsonObject? = null,
)

/** Streaming payload: exactly one member is set. */
@Serializable
public data class StreamResponse(
    val task: Task? = null,
    val message: Message? = null,
    val statusUpdate: TaskStatusUpdateEvent? = null,
    val artifactUpdate: TaskArtifactUpdateEvent? = null,
) {
    public companion object {
        @JvmStatic
        public fun of(task: Task): StreamResponse = StreamResponse(task = task)

        @JvmStatic
        public fun of(message: Message): StreamResponse = StreamResponse(message = message)

        @JvmStatic
        public fun of(event: TaskStatusUpdateEvent): StreamResponse = StreamResponse(statusUpdate = event)

        @JvmStatic
        public fun of(event: TaskArtifactUpdateEvent): StreamResponse = StreamResponse(artifactUpdate = event)
    }
}

/** `SendMessage` result: a [task] or a [message]. */
@Serializable
public data class SendMessageResult(
    val task: Task? = null,
    val message: Message? = null,
)

@Serializable
public data class AuthenticationInfo(
    val scheme: String,
    val credentials: String? = null,
)

@Serializable
public data class TaskPushNotificationConfig(
    val taskId: String,
    val url: String,
    val id: String? = null,
    val token: String? = null,
    val authentication: AuthenticationInfo? = null,
    val tenant: String? = null,
)

@Serializable
public data class SendMessageConfiguration(
    val acceptedOutputModes: List<String>? = null,
    val historyLength: Int? = null,
    val returnImmediately: Boolean? = null,
    val taskPushNotificationConfig: TaskPushNotificationConfig? = null,
)

// ---- request params ----

@Serializable
public data class SendMessageParams(
    val message: Message,
    val configuration: SendMessageConfiguration? = null,
    val metadata: JsonObject? = null,
    val tenant: String? = null,
)

@Serializable
public data class GetTaskParams(
    val id: String,
    val historyLength: Int? = null,
    val tenant: String? = null,
)

/** `CancelTask` and `SubscribeToTask` params. */
@Serializable
public data class TaskIdParams(
    val id: String,
    val tenant: String? = null,
)

@Serializable
public data class PushConfigIdParams(
    val taskId: String,
    val id: String,
    val tenant: String? = null,
)

// ---- JSON-RPC envelopes ----

@Serializable
public data class JsonRpcError(
    val code: Int,
    val message: String,
    val data: JsonElement? = null,
)

@OptIn(ExperimentalSerializationApi::class)
@Serializable
public data class JsonRpcRequest<P>(
    val method: String,
    val params: P? = null,
    val id: JsonElement? = null,
    @EncodeDefault val jsonrpc: String = "2.0",
)

@OptIn(ExperimentalSerializationApi::class)
@Serializable
public data class JsonRpcResponse<R>(
    val result: R? = null,
    val error: JsonRpcError? = null,
    val id: JsonElement? = null,
    @EncodeDefault val jsonrpc: String = "2.0",
)

/** JSON-RPC and A2A error codes. */
public object ErrorCodes {
    public const val PARSE_ERROR: Int = -32700
    public const val INVALID_REQUEST: Int = -32600
    public const val METHOD_NOT_FOUND: Int = -32601
    public const val INVALID_PARAMS: Int = -32602
    public const val INTERNAL_ERROR: Int = -32603
    public const val TASK_NOT_FOUND: Int = -32001
    public const val TASK_NOT_CANCELABLE: Int = -32002
    public const val PUSH_NOTIFICATION_NOT_SUPPORTED: Int = -32003
    public const val UNSUPPORTED_OPERATION: Int = -32004
    public const val CONTENT_TYPE_NOT_SUPPORTED: Int = -32005
    public const val INVALID_AGENT_RESPONSE: Int = -32006
    public const val EXTENDED_AGENT_CARD_NOT_CONFIGURED: Int = -32007
    public const val EXTENSION_SUPPORT_REQUIRED: Int = -32008
    public const val VERSION_NOT_SUPPORTED: Int = -32009
}

/** JSON-RPC method names of the 1.0.0 binding. */
public object Methods {
    public const val SEND_MESSAGE: String = "SendMessage"
    public const val SEND_STREAMING_MESSAGE: String = "SendStreamingMessage"
    public const val GET_TASK: String = "GetTask"
    public const val CANCEL_TASK: String = "CancelTask"
    public const val SUBSCRIBE_TO_TASK: String = "SubscribeToTask"
    public const val CREATE_PUSH_CONFIG: String = "CreateTaskPushNotificationConfig"
    public const val GET_PUSH_CONFIG: String = "GetTaskPushNotificationConfig"
    public const val GET_EXTENDED_AGENT_CARD: String = "GetExtendedAgentCard"
}

// ---- agent card ----

@Serializable
public data class AgentInterface(
    val url: String,
    val protocolBinding: String = "JSONRPC",
    val protocolVersion: String = "1.0",
    val tenant: String? = null,
)

@Serializable
public data class AgentProvider(
    val organization: String,
    val url: String,
)

@Serializable
public data class AgentCapabilities(
    val streaming: Boolean? = null,
    val pushNotifications: Boolean? = null,
    val extendedAgentCard: Boolean? = null,
)

@Serializable
public data class AgentSkill(
    val id: String,
    val name: String,
    val description: String,
    val tags: List<String> = emptyList(),
    val examples: List<String>? = null,
    val inputModes: List<String>? = null,
    val outputModes: List<String>? = null,
)

@Serializable
public data class AgentCard(
    val name: String,
    val description: String,
    val version: String,
    val supportedInterfaces: List<AgentInterface>,
    val capabilities: AgentCapabilities,
    val defaultInputModes: List<String>,
    val defaultOutputModes: List<String>,
    val skills: List<AgentSkill>,
    val provider: AgentProvider? = null,
    val documentationUrl: String? = null,
    val iconUrl: String? = null,
    val securitySchemes: Map<String, JsonElement>? = null,
)
