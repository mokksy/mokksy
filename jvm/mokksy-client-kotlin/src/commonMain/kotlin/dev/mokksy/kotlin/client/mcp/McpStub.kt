package dev.mokksy.kotlin.client.mcp

import dev.mokksy.kotlin.client.Definition
import dev.mokksy.kotlin.client.Matched
import dev.mokksy.kotlin.client.MokksyClient
import dev.mokksy.kotlin.client.PlainStub
import dev.mokksy.kotlin.client.RegisteredStub
import dev.mokksy.kotlin.client.ReplyOptions
import dev.mokksy.kotlin.client.RequestSpec
import dev.mokksy.kotlin.client.jsonOf
import kotlinx.serialization.json.put

/** A JSON-RPC request of MCP. */
public class McpSpec internal constructor(
    definition: Definition,
) : RequestSpec(definition) {
    /** JSON-RPC method, e.g. `tools/list`, `tools/call`, `resources/read`, `server/discover`. */
    public var method: String? by Matched("/method")

    /** A request names a tool or a prompt, not both: the last one assigned wins. */
    public var toolName: String?
        get() = definition.values["toolName"] as String?
        set(value): Unit = name("toolName", "promptName", value)

    public var promptName: String?
        get() = definition.values["promptName"] as String?
        set(value): Unit = name("promptName", "toolName", value)

    public var resourceUri: String? by Matched("/params/uri")

    private fun name(
        property: String,
        other: String,
        value: String?,
    ) {
        // null removes only its own condition
        if (value == null && other in definition.values) return
        property(property, "/params/name", value)
        definition = definition.copy(values = definition.values - other)
    }
}

/**
 * MCP stubs: stateless JSON-RPC replies that echo the request `id`. Match a method and its params,
 * then supply the `result`; the server is not tied to a protocol revision.
 *
 * ```kotlin
 * mokksy.mcp {
 *     method = "tools/call"
 *     toolName = "weather"
 * }.replyToolText("Sunny")
 * ```
 */
public class McpStub internal constructor(
    client: MokksyClient,
    path: String,
) : PlainStub<McpStub, McpSpec>(client, path, "POST") {
    override fun newInstance(): McpStub = McpStub(client, path)

    override fun spec(definition: Definition): McpSpec = McpSpec(definition)

    /**
     * Replies with this JSON-RPC `result`.
     *
     * [result] is any JSON value: a map, list, array, primitive, `null` or `JsonElement`; a `String` is a JSON string.
     */
    public suspend infix fun replyResult(result: Any?): RegisteredStub = replyResult(result) {}

    public suspend fun replyResult(
        result: Any?,
        block: ReplyOptions.() -> Unit,
    ): RegisteredStub = result("mcp.result", result, block)

    /** As [replyResult], delivered as a single SSE `message` event (Streamable HTTP). */
    public suspend infix fun replyResultAsSse(result: Any?): RegisteredStub = replyResultAsSse(result) {}

    public suspend fun replyResultAsSse(
        result: Any?,
        block: ReplyOptions.() -> Unit,
    ): RegisteredStub = result("mcp.result.sse", result, block)

    /** Replies to `tools/call` with one text content block. */
    public suspend infix fun replyToolText(text: String): RegisteredStub = replyToolText(text) {}

    public suspend fun replyToolText(
        text: String,
        block: ReplyOptions.() -> Unit,
    ): RegisteredStub =
        replyResult(mapOf("content" to listOf(mapOf("type" to "text", "text" to text)), "isError" to false), block)

    /** Replies with a JSON-RPC error. */
    public suspend fun replyRpcError(
        code: Int,
        message: String,
    ): RegisteredStub = replyRpcError(code, message) {}

    public suspend fun replyRpcError(
        code: Int,
        message: String,
        block: ReplyOptions.() -> Unit,
    ): RegisteredStub =
        answer("mcp.error", ReplyOptions().apply(block)) {
            put("code", code)
            put("message", message)
        }

    private suspend fun result(
        kind: String,
        result: Any?,
        block: ReplyOptions.() -> Unit,
    ): RegisteredStub {
        val json = jsonOf(result)
        return answer(kind, ReplyOptions().apply(block)) { put("result", json) }
    }
}
