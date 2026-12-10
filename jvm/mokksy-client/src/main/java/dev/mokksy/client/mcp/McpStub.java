package dev.mokksy.client.mcp;

import dev.mokksy.client.MokksyServer;
import dev.mokksy.client.RegisteredStub;
import dev.mokksy.client.Stub;

/**
 * MCP stubs: stateless JSON-RPC replies that echo the request {@code id}. Match a method and its params,
 * then supply the {@code result}; the server is not tied to a protocol revision.
 *
 * <pre>{@code
 * mokksy.mcp().method("tools/call").toolName("weather").replyToolText("Sunny");
 * }</pre>
 */
public final class McpStub extends Stub<McpStub> {
  public McpStub(MokksyServer server, String path) {
    super(server, path);
  }

  /** JSON-RPC method, e.g. {@code tools/list}, {@code tools/call}, {@code resources/read}, {@code server/discover}. */
  public McpStub method(String v) { return matchEquals("/method", json(v)); }
  public McpStub toolName(String v) { return matchEquals("/params/name", json(v)); }
  public McpStub promptName(String v) { return matchEquals("/params/name", json(v)); }
  public McpStub resourceUri(String v) { return matchEquals("/params/uri", json(v)); }

  /** Replies with the given JSON as the JSON-RPC {@code result}. */
  public RegisteredStub replyResult(String resultJson) {
    return send("mcp.result", "\"result\":" + resultJson);
  }

  /** Same as {@link #replyResult} but delivered as a single SSE {@code message} event (Streamable HTTP). */
  public RegisteredStub replyResultAsSse(String resultJson) {
    return send("mcp.result.sse", "\"result\":" + resultJson);
  }

  /** Replies to {@code tools/call} with one text content block. */
  public RegisteredStub replyToolText(String text) {
    return replyResult("{\"content\":[{\"type\":\"text\",\"text\":" + json(text) + "}],\"isError\":false}");
  }

  /** Replies with a JSON-RPC error. */
  public RegisteredStub replyRpcError(int code, String message) {
    return send("mcp.error", "\"code\":" + code + ",\"message\":" + json(message));
  }
}
