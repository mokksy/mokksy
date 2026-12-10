package dev.mokksy.client.kt.a2a

import dev.mokksy.client.kt.MokksyServer
import dev.mokksy.client.kt.RegisteredStub

import dev.mokksy.aimocks.a2a.model.AgentCard
import dev.mokksy.aimocks.a2a.model.AgentCardBuilder
import dev.mokksy.aimocks.a2a.model.JsonRpcError
import dev.mokksy.aimocks.a2a.model.Message
import dev.mokksy.aimocks.a2a.model.Methods
import dev.mokksy.aimocks.a2a.model.PushConfigBuilder
import dev.mokksy.aimocks.a2a.model.SendMessageResult
import dev.mokksy.aimocks.a2a.model.StreamResponse
import dev.mokksy.aimocks.a2a.model.Task
import dev.mokksy.aimocks.a2a.model.TaskBuilder
import dev.mokksy.aimocks.a2a.model.TaskPushNotificationConfig
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.toList
import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.time.Duration as KDuration
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid

// Typed A2A 1.0.0 sugar: `a2a.sendMessage() responds { id = 1; task { ... } }`, over the version-agnostic [A2AStub].

private val json = Json { encodeDefaults = true }

/** A2A mock rooted at a unique path, so tests can share one server. */
@Suppress("TooManyFunctions") // one method per A2A JSON-RPC operation
@OptIn(ExperimentalUuidApi::class)
public class A2aMock(private val server: MokksyServer, private val prefix: String = "/a2a-${Uuid.random()}") {
    public fun baseUrl(): String = server.baseUrl() + prefix

    /** Fails on unmatched requests under this mock's path; other tests sharing the server are ignored. */
    public suspend fun verifyNoUnexpectedRequests() {
        val unmatched =
            Json.parseToJsonElement(server.unmatchedRequests()).jsonArray.filter {
                val path = it.jsonObject.getValue("path").jsonPrimitive.content
                path == prefix || path.startsWith("$prefix/")
            }
        if (unmatched.isNotEmpty()) throw AssertionError("Unexpected requests: $unmatched")
    }

    public fun sendMessage(): SendMessageStep = SendMessageStep(rpc(Methods.SEND_MESSAGE))

    public fun getTask(): TaskStep = TaskStep(rpc(Methods.GET_TASK))

    public fun cancelTask(): TaskStep = TaskStep(rpc(Methods.CANCEL_TASK))

    public fun sendMessageStreaming(): StreamStep = StreamStep(rpc(Methods.SEND_STREAMING_MESSAGE))

    public fun subscribeToTask(): StreamStep = StreamStep(rpc(Methods.SUBSCRIBE_TO_TASK))

    public fun createTaskPushNotificationConfig(): PushConfigStep = PushConfigStep(rpc(Methods.CREATE_PUSH_CONFIG))

    public fun getTaskPushNotificationConfig(): PushConfigStep = PushConfigStep(rpc(Methods.GET_PUSH_CONFIG))

    public fun agentCard(): AgentCardStep = AgentCardStep(server, prefix)

    public fun getExtendedAgentCard(): ExtendedCardStep = ExtendedCardStep(rpc(Methods.GET_EXTENDED_AGENT_CARD))

    private fun rpc(method: String) = server.a2a(prefix).method(method)
}

/** Fields shared by every JSON-RPC reply: the pinned response id, an error and a delay. */
public open class RpcReply {
    public var id: Any? = null
    public var error: JsonRpcError? = null
    public var delay: KDuration = KDuration.ZERO
}

public class TaskReply : RpcReply() {
    public var result: Task? = null

    public fun result(block: TaskBuilder.() -> Unit) {
        result = TaskBuilder().apply(block).build()
    }
}

public class SendMessageReply : RpcReply() {
    public var result: SendMessageResult? = null

    public fun task(block: TaskBuilder.() -> Unit) {
        result = SendMessageResult(task = TaskBuilder().apply(block).build())
    }

    public fun message(message: Message) {
        result = SendMessageResult(message = message)
    }
}

public class PushConfigReply : RpcReply() {
    public var result: TaskPushNotificationConfig? = null

    public fun result(block: PushConfigBuilder.() -> Unit) {
        result = PushConfigBuilder().apply(block).build()
    }
}

public class CardReply {
    public var card: AgentCard? = null

    public var delay: KDuration = KDuration.ZERO

    public fun card(block: AgentCardBuilder.() -> Unit) {
        card = AgentCardBuilder().apply(block).build()
    }
}

public class EventsReply {
    /** Collected in full when the stub is registered, so it must be finite; use [delayBetweenChunks] for timing. */
    public var responseFlow: Flow<StreamResponse>? = null
    public var delayBetweenChunks: KDuration = KDuration.ZERO
    public var delay: KDuration = KDuration.ZERO
}

public class TaskStep(private val stub: A2AStub) {
    public suspend infix fun responds(block: TaskReply.() -> Unit): RegisteredStub {
        val r = TaskReply().also { it.delay = stub.initialDelay }.apply(block)
        return stub.reply(r, r.result, Task.serializer())
    }
}

public class SendMessageStep(private val stub: A2AStub) {
    public suspend infix fun responds(block: SendMessageReply.() -> Unit): RegisteredStub {
        val r = SendMessageReply().also { it.delay = stub.initialDelay }.apply(block)
        return stub.reply(r, r.result, SendMessageResult.serializer())
    }
}

public class PushConfigStep(private val stub: A2AStub) {
    public suspend infix fun responds(block: PushConfigReply.() -> Unit): RegisteredStub {
        val r = PushConfigReply().also { it.delay = stub.initialDelay }.apply(block)
        return stub.reply(r, r.result, TaskPushNotificationConfig.serializer())
    }
}

public class StreamStep(private val stub: A2AStub) {
    public suspend infix fun responds(block: EventsReply.() -> Unit): RegisteredStub {
        val r =
            EventsReply().also {
                it.delay = stub.initialDelay
                it.delayBetweenChunks = stub.chunkDelay
            }.apply(block)
        val events = requireNotNull(r.responseFlow) { "responseFlow is required" }.toList()
        return stub.delay(r.delay).delayBetweenChunks(r.delayBetweenChunks)
            .replyEvents(events.map { json.encodeToString(StreamResponse.serializer(), it) })
    }
}

public class AgentCardStep(private val server: MokksyServer, private val prefix: String) {
    public suspend infix fun responds(block: CardReply.() -> Unit): RegisteredStub {
        val reply = CardReply().apply(block)
        val card = json.encodeToString(requireNotNull(reply.card) { "card is required" })
        return RegisteredStub(server, server.agentCard(prefix, card, reply.delay))
    }
}

public class ExtendedCardStep(private val stub: A2AStub) {
    public suspend infix fun responds(block: CardReply.() -> Unit): RegisteredStub {
        val reply = CardReply().also { it.delay = stub.initialDelay }.apply(block)
        val card = json.encodeToString(requireNotNull(reply.card) { "card is required" })
        return stub.delay(reply.delay).replyResult(card)
    }
}

private suspend fun <T : Any> A2AStub.reply(
    r: RpcReply,
    result: T?,
    serializer: KSerializer<T>,
): RegisteredStub {
    delay(r.delay)
    r.id?.let { responseId(if (it is String) Json.encodeToString(it) else it.toString()) }
    val error = r.error
    return if (error != null) {
        replyRpcError(error.code, error.message)
    } else {
        replyResult(json.encodeToString(serializer, requireNotNull(result) { "result or error is required" }))
    }
}
