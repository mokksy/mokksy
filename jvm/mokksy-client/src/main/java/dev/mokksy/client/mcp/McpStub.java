package dev.mokksy.client.mcp;

import dev.mokksy.client.MokksyClient;
import dev.mokksy.client.PlainStub;
import dev.mokksy.client.RegisteredStub;
import dev.mokksy.client.ReplyOptions;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Consumer;

/**
 * MCP stubs: stateless JSON-RPC replies that echo the request {@code id}. Match a method and its params,
 * then supply the {@code result} as a native value; the server is not tied to a protocol revision.
 *
 * <pre>{@code
 * mokksy.mcp().method("tools/call").toolName("weather").replyToolText("Sunny");
 * }</pre>
 */
public final class McpStub extends PlainStub<McpStub> {
  /** Use {@link MokksyClient#mcp()}. */
  public McpStub(MokksyClient server, String path) {
    super(server, "POST", path);
  }

  /** JSON-RPC method, e.g. {@code tools/list}, {@code tools/call}, {@code resources/read}, {@code server/discover}. */
  public McpStub method(String value) { return body("/method", value); }
  public McpStub toolName(String value) { return body("/params/name", value); }
  public McpStub promptName(String value) { return body("/params/name", value); }
  public McpStub resourceUri(String value) { return body("/params/uri", value); }

  /** Replies with the value as the JSON-RPC {@code result}. */
  public RegisteredStub replyResult(Object result) {
    return replyResult(result, options -> {});
  }

  public RegisteredStub replyResult(Object result, Consumer<? super ReplyOptions> configure) {
    return result("mcp.result", result, configure);
  }

  /** Same as {@link #replyResult} but delivered as a single SSE {@code message} event (Streamable HTTP). */
  public RegisteredStub replyResultAsSse(Object result) {
    return replyResultAsSse(result, options -> {});
  }

  public RegisteredStub replyResultAsSse(Object result, Consumer<? super ReplyOptions> configure) {
    return result("mcp.result.sse", result, configure);
  }

  /** Replies to {@code tools/call} with one text content block. */
  public RegisteredStub replyToolText(String text) {
    return replyToolText(text, options -> {});
  }

  public RegisteredStub replyToolText(String text, Consumer<? super ReplyOptions> configure) {
    var content = Map.of("type", "text", "text", Objects.requireNonNull(text));
    return replyResult(Map.of("content", List.of(content), "isError", false), configure);
  }

  /** Replies with a JSON-RPC error. */
  public RegisteredStub replyRpcError(int code, String message) {
    return replyRpcError(code, message, options -> {});
  }

  public RegisteredStub replyRpcError(int code, String message, Consumer<? super ReplyOptions> configure) {
    var fields = options(configure);
    fields.addProperty("code", code);
    fields.addProperty("message", message);
    return answer("mcp.error", fields, Route.SAME);
  }

  private RegisteredStub result(String kind, Object result, Consumer<? super ReplyOptions> configure) {
    var fields = options(configure);
    fields.add("result", tree(result));
    return answer(kind, fields, Route.SAME);
  }
}
