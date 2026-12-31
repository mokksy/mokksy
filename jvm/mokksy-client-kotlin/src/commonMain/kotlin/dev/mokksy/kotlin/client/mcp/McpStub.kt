package dev.mokksy.kotlin.client.mcp

import dev.mokksy.kotlin.client.MokksyServer
import dev.mokksy.kotlin.client.RegisteredStub
import dev.mokksy.kotlin.client.Stub
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

/**
 * MCP stubs: stateless JSON-RPC replies that echo the request `id`. Match a method and its params,
 * then supply the `result`; the server is not tied to a protocol revision.
 *
 * ```kotlin
 * mokksy.mcp().method("tools/call").toolName("weather").replyToolText("Sunny")
 * ```
 */
public class McpStub internal constructor(
    server: MokksyServer,
    path: String,
) : Stub<McpStub>(server, path) {
    override fun newInstance(): Stub<McpStub> = McpStub(server, path)

    /** JSON-RPC method, e.g. `tools/list`, `tools/call`, `resources/read`, `server/discover`. */
    public fun method(value: String): McpStub = matchValue("/method", value)

    public fun toolName(value: String): McpStub = matchValue("/params/name", value)

    public fun promptName(value: String): McpStub = matchValue("/params/name", value)

    public fun resourceUri(value: String): McpStub = matchValue("/params/uri", value)

    /** Replies with the given JSON as the JSON-RPC `result`. */
    public suspend fun replyResult(resultJson: String): RegisteredStub {
        return send("mcp.result") { put("result", Json.parseToJsonElement(resultJson)) }
    }

    /** Same as [replyResult] but delivered as a single SSE `message` event (Streamable HTTP). */
    public suspend fun replyResultAsSse(resultJson: String): RegisteredStub {
        return send("mcp.result.sse") { put("result", Json.parseToJsonElement(resultJson)) }
    }

    /** Replies to `tools/call` with one text content block. */
    public suspend fun replyToolText(text: String): RegisteredStub {
        return replyResult(
            buildJsonObject {
                putJsonArray("content") {
                    addJsonObject {
                        put("type", "text")
                        put("text", text)
                    }
                }
                put("isError", false)
            }.toString(),
        )
    }

    /** Replies with a JSON-RPC error. */
    public suspend fun replyRpcError(
        code: Int,
        message: String,
    ): RegisteredStub {
        return send("mcp.error") {
            put("code", code)
            put("message", message)
        }
    }
}
