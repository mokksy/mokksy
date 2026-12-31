package dev.mokksy.kotlin.client.a2a

import dev.mokksy.kotlin.client.MokksyServer
import dev.mokksy.kotlin.client.RegisteredStub
import dev.mokksy.kotlin.client.Stub

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.put
import kotlin.time.Duration

/**
 * A2A stubs: JSON-RPC 2.0 over `POST`. Method names and payloads are yours, so both A2A 0.3.0
 * (`message/send`) and 1.0.0 (`SendMessage`) can be mocked.
 *
 * ```kotlin
 * mokksy.a2a().method("SendMessage").replyResult("""{"id":"t1"}""")
 * ```
 */
public class A2AStub internal constructor(
    server: MokksyServer,
    path: String,
) : Stub<A2AStub>(server, path) {
    override fun newInstance(): Stub<A2AStub> = A2AStub(server, path)

    public fun method(value: String): A2AStub = matchValue("/method", value)

    /** Pins the response `id` (JSON literal); by default the request id is echoed. */
    public fun responseId(jsonLiteral: String): A2AStub = derive { copy(responseId = jsonLiteral) }

    /** Streams events without the JSON-RPC envelope. */
    public fun bareEvents(): A2AStub = derive { copy(bareEvents = true) }

    public fun delayBetweenChunks(value: Duration): A2AStub = derive { copy(chunkDelay = value) }

    public suspend fun replyResult(resultJson: String): RegisteredStub {
        return send("a2a.result") {
            putId()
            put("result", Json.parseToJsonElement(resultJson))
        }
    }

    public suspend fun replyRpcError(
        code: Int,
        message: String,
    ): RegisteredStub {
        return send("a2a.error") {
            putId()
            put("code", code)
            put("message", message)
        }
    }

    /** Replies with an SSE stream, one event per JSON object. */
    public suspend fun replyEvents(eventsJson: List<String>): RegisteredStub {
        return send("a2a.stream") {
            putId()
            if (definition.bareEvents) put("bare", true)
            putChunkDelay(chunkDelay)
            put("events", JsonArray(eventsJson.map(Json::parseToJsonElement)))
        }
    }

    private fun JsonObjectBuilder.putId() {
        definition.responseId?.let { put("id", Json.parseToJsonElement(it)) }
    }
}
