package dev.mokksy.kotlin.client.a2a

import dev.mokksy.kotlin.client.A2aOptions
import dev.mokksy.kotlin.client.MokksyClient
import dev.mokksy.kotlin.client.MokksyDsl
import dev.mokksy.kotlin.client.RegisteredStub

import dev.mokksy.a2a.models.AgentCard
import dev.mokksy.a2a.models.AgentCardBuilder
import dev.mokksy.a2a.models.JsonRpcError
import dev.mokksy.a2a.models.Message
import dev.mokksy.a2a.models.Methods
import dev.mokksy.a2a.models.PushConfigBuilder
import dev.mokksy.a2a.models.SendMessageResult
import dev.mokksy.a2a.models.StreamResponse
import dev.mokksy.a2a.models.Task
import dev.mokksy.a2a.models.TaskBuilder
import dev.mokksy.a2a.models.TaskPushNotificationConfig
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.toList
import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlin.time.Duration as KDuration
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid

// Typed A2A 1.0.0 sugar: `a2a.sendMessage() reply { id = 1; task { ... } }`, over the version-agnostic [A2AStub].

private val json = Json { encodeDefaults = true }

/** A2A mock rooted at a unique path, so tests can share one client. */
@Suppress("TooManyFunctions") // one method per A2A JSON-RPC operation
@OptIn(ExperimentalUuidApi::class)
public class A2aMock(
    private val client: MokksyClient,
    private val prefix: String,
) {
    /** A mock at a unique path. */
    public constructor(client: MokksyClient) : this(client, "/a2a-${Uuid.random()}")

    public fun baseUrl(): String = client.baseUrl() + prefix

    /**
     * Fails on unmatched requests under this mock's path; other tests sharing the server are ignored. Also fails if the
     * journal dropped any unmatched request, since its path is no longer known.
     */
    public suspend fun verifyNoUnexpectedRequests(): Unit =
        client.verifyNoUnmatched { it.path == prefix || it.path.startsWith("$prefix/") }

    public fun sendMessage(): SendMessageStep = SendMessageStep(rpc(Methods.SEND_MESSAGE))

    public fun getTask(): TaskStep = TaskStep(rpc(Methods.GET_TASK))

    public fun cancelTask(): TaskStep = TaskStep(rpc(Methods.CANCEL_TASK))

    public fun sendMessageStreaming(): StreamStep = StreamStep(rpc(Methods.SEND_STREAMING_MESSAGE))

    public fun subscribeToTask(): StreamStep = StreamStep(rpc(Methods.SUBSCRIBE_TO_TASK))

    public fun createTaskPushNotificationConfig(): PushConfigStep = PushConfigStep(rpc(Methods.CREATE_PUSH_CONFIG))

    public fun getTaskPushNotificationConfig(): PushConfigStep = PushConfigStep(rpc(Methods.GET_PUSH_CONFIG))

    public fun agentCard(): AgentCardStep = AgentCardStep(client, prefix)

    public fun getExtendedAgentCard(): ExtendedCardStep = ExtendedCardStep(rpc(Methods.GET_EXTENDED_AGENT_CARD))

    private fun rpc(rpcMethod: String) = client.a2a(prefix) { method = rpcMethod }
}

/** Fields shared by every JSON-RPC reply: the pinned response id, an error and a delay. */
@MokksyDsl
public open class RpcReply internal constructor() {
    public var id: Any? = null
    public var error: JsonRpcError? = null
    public var delay: KDuration = KDuration.ZERO
}

public class TaskReply internal constructor() : RpcReply() {
    public var result: Task? = null

    public fun result(block: TaskBuilder.() -> Unit) {
        result = TaskBuilder().apply(block).build()
    }
}

public class SendMessageReply internal constructor() : RpcReply() {
    public var result: SendMessageResult? = null

    public fun task(block: TaskBuilder.() -> Unit) {
        result = SendMessageResult(task = TaskBuilder().apply(block).build())
    }

    public fun message(message: Message) {
        result = SendMessageResult(message = message)
    }
}

public class PushConfigReply internal constructor() : RpcReply() {
    public var result: TaskPushNotificationConfig? = null

    public fun result(block: PushConfigBuilder.() -> Unit) {
        result = PushConfigBuilder().apply(block).build()
    }
}

@MokksyDsl
public class CardReply internal constructor() {
    public var card: AgentCard? = null

    public var delay: KDuration = KDuration.ZERO

    public fun card(block: AgentCardBuilder.() -> Unit) {
        card = AgentCardBuilder().apply(block).build()
    }
}

@MokksyDsl
public class EventsReply internal constructor() {
    /** Collected in full when the stub is registered, so it must be finite; use [chunkDelay] for timing. */
    public var responseFlow: Flow<StreamResponse>? = null
    public var chunkDelay: KDuration = KDuration.ZERO
    public var delay: KDuration = KDuration.ZERO
}

public class TaskStep internal constructor(
    private val stub: A2AStub,
) {
    public suspend infix fun reply(block: TaskReply.() -> Unit): RegisteredStub {
        val r = TaskReply().apply(block)
        return stub.reply(r, r.result, Task.serializer())
    }
}

public class SendMessageStep internal constructor(
    private val stub: A2AStub,
) {
    public suspend infix fun reply(block: SendMessageReply.() -> Unit): RegisteredStub {
        val r = SendMessageReply().apply(block)
        return stub.reply(r, r.result, SendMessageResult.serializer())
    }
}

public class PushConfigStep internal constructor(
    private val stub: A2AStub,
) {
    public suspend infix fun reply(block: PushConfigReply.() -> Unit): RegisteredStub {
        val r = PushConfigReply().apply(block)
        return stub.reply(r, r.result, TaskPushNotificationConfig.serializer())
    }
}

public class StreamStep internal constructor(
    private val stub: A2AStub,
) {
    public suspend infix fun reply(block: EventsReply.() -> Unit): RegisteredStub {
        val r = EventsReply().apply(block)
        val events = requireNotNull(r.responseFlow) { "responseFlow is required" }.toList()
        return stub.replyEvents(events.map { it.toJsonObject(StreamResponse.serializer()) }) {
            delay = r.delay
            chunkDelay = r.chunkDelay
        }
    }
}

public class AgentCardStep internal constructor(
    private val client: MokksyClient,
    private val prefix: String,
) {
    public suspend infix fun reply(block: CardReply.() -> Unit): RegisteredStub {
        val card = CardReply().apply(block)
        val result = requireNotNull(card.card) { "card is required" }.toJsonObject(AgentCard.serializer())
        return client.agentCard(prefix, result) { delay = card.delay }
    }
}

public class ExtendedCardStep internal constructor(
    private val stub: A2AStub,
) {
    public suspend infix fun reply(block: CardReply.() -> Unit): RegisteredStub {
        val card = CardReply().apply(block)
        val result = requireNotNull(card.card) { "card is required" }.toJsonObject(AgentCard.serializer())
        return stub.replyResult(result) { delay = card.delay }
    }
}

private fun <T> T.toJsonObject(serializer: KSerializer<T>): JsonObject =
    json.encodeToJsonElement(serializer, this).jsonObject

private suspend fun <T : Any> A2AStub.reply(
    r: RpcReply,
    result: T?,
    serializer: KSerializer<T>,
): RegisteredStub {
    val error = r.error
    val options: A2aOptions.() -> Unit = {
        responseId = r.id
        delay = r.delay
    }
    return if (error != null) {
        replyRpcError(error.code, error.message, options)
    } else {
        replyResult(requireNotNull(result) { "result or error is required" }.toJsonObject(serializer), options)
    }
}
