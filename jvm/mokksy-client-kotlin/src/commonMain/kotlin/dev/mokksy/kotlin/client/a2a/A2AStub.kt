package dev.mokksy.kotlin.client.a2a

import dev.mokksy.kotlin.client.A2aBareOptions
import dev.mokksy.kotlin.client.A2aOptions
import dev.mokksy.kotlin.client.A2aStreamOptions
import dev.mokksy.kotlin.client.Definition
import dev.mokksy.kotlin.client.Matched
import dev.mokksy.kotlin.client.MokksyClient
import dev.mokksy.kotlin.client.PlainStub
import dev.mokksy.kotlin.client.RegisteredStub
import dev.mokksy.kotlin.client.RequestSpec
import dev.mokksy.kotlin.client.jsonOf
import dev.mokksy.kotlin.client.putMillis
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/** A JSON-RPC request of A2A. */
public class A2aSpec internal constructor(
    definition: Definition,
) : RequestSpec(definition) {
    public var method: String? by Matched("/method")
}

/**
 * A2A stubs: JSON-RPC 2.0 over `POST`. Method names and payloads are yours, so both A2A 0.3.0
 * (`message/send`) and 1.0.0 (`SendMessage`) can be mocked.
 *
 * ```kotlin
 * mokksy.a2a { method = "SendMessage" }.replyResult(mapOf("id" to "t1"))
 * ```
 *
 * See the [A2A specification](https://a2a-protocol.org/latest/specification/).
 */
@Suppress("TooManyFunctions") // each reply verb with and without options
public class A2AStub internal constructor(
    client: MokksyClient,
    path: String,
) : PlainStub<A2AStub, A2aSpec>(client, path, "POST") {
    override fun newInstance(): A2AStub = A2AStub(client, path)

    override fun spec(definition: Definition): A2aSpec = A2aSpec(definition)

    /** Replies with this JSON-RPC `result`. [result] is any JSON value: a map, list, array, primitive, `null` or `JsonElement`. */
    public suspend infix fun replyResult(result: Any?): RegisteredStub = replyResult(result) {}

    public suspend fun replyResult(
        result: Any?,
        block: A2aOptions.() -> Unit,
    ): RegisteredStub {
        val json = jsonOf(result)
        return answer("a2a.result", A2aOptions().apply(block)) { put("result", json) }
    }

    public suspend fun replyRpcError(
        code: Int,
        message: String,
    ): RegisteredStub = replyRpcError(code, message) {}

    public suspend fun replyRpcError(
        code: Int,
        message: String,
        block: A2aOptions.() -> Unit,
    ): RegisteredStub =
        answer("a2a.error", A2aOptions().apply(block)) {
            put("code", code)
            put("message", message)
        }

    /** Streams one JSON-RPC result per SSE event; each is a JSON value, as in [replyResult]. */
    public suspend infix fun replyEvents(events: List<Any?>): RegisteredStub = replyEvents(events) {}

    public suspend fun replyEvents(
        events: List<Any?>,
        block: A2aStreamOptions.() -> Unit,
    ): RegisteredStub {
        val json = jsonOf(events)
        val options = A2aStreamOptions().apply(block)
        return answer("a2a.stream", options) {
            putMillis("chunkDelayMs", options.chunkDelay)
            put("events", json)
        }
    }

    /** Streams the events, then a JSON-RPC error that ends the stream. */
    public suspend fun replyEventsThenError(
        events: List<Any?>,
        code: Int,
        message: String,
    ): RegisteredStub = replyEventsThenError(events, code, message) {}

    public suspend fun replyEventsThenError(
        events: List<Any?>,
        code: Int,
        message: String,
        block: A2aStreamOptions.() -> Unit,
    ): RegisteredStub {
        val json = jsonOf(events)
        val options = A2aStreamOptions().apply(block)
        return answer("a2a.stream", options) {
            putMillis("chunkDelayMs", options.chunkDelay)
            put("events", json)
            putJsonObject("error") {
                put("code", code)
                put("message", message)
            }
        }
    }

    /** Streams unwrapped events for the HTTP+JSON binding. */
    public suspend infix fun replyBareEvents(events: List<Any?>): RegisteredStub =
        replyBareEvents(events) {}

    public suspend fun replyBareEvents(
        events: List<Any?>,
        block: A2aBareOptions.() -> Unit,
    ): RegisteredStub {
        val json = jsonOf(events)
        val options = A2aBareOptions().apply(block)
        return answer("a2a.stream", options) {
            putMillis("chunkDelayMs", options.chunkDelay)
            put("events", json)
            put("bare", true)
        }
    }
}
