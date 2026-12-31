package dev.mokksy.client.a2a;

import dev.mokksy.client.MokksyServer;
import dev.mokksy.client.RegisteredStub;
import dev.mokksy.client.Stub;

import java.time.Duration;
import java.util.List;

/**
 * A2A stubs: JSON-RPC 2.0 posted to {@code /}. Method names and payloads are yours, so both A2A 0.3.0
 * ({@code message/send}) and 1.0.0 ({@code SendMessage}) can be mocked.
 *
 * <pre>{@code
 * mokksy.a2a().method("SendMessage").replyResult("{\"id\":\"t1\"}");
 * }</pre>
 */
public final class A2AStub extends Stub<A2AStub> {
  private String id;
  private boolean bare;
  private Duration chunkDelay = Duration.ZERO;

  public A2AStub(MokksyServer server, String path) {
    super(server, path);
  }

  public A2AStub method(String v) { return matchEquals("/method", json(v)); }

  /** Pins the response {@code id} (JSON literal); by default the request id is echoed. */
  public A2AStub responseId(String jsonLiteral) {
    var next = copy();
    next.id = jsonLiteral;
    return next;
  }

  /** Streams events without the JSON-RPC envelope. */
  public A2AStub bareEvents() {
    var next = copy();
    next.bare = true;
    return next;
  }

  public A2AStub delayBetweenChunks(Duration d) {
    var next = copy();
    next.chunkDelay = d;
    return next;
  }

  public RegisteredStub replyResult(String resultJson) {
    return send("a2a.result", idField() + "\"result\":" + resultJson);
  }

  public RegisteredStub replyRpcError(int code, String message) {
    return send("a2a.error", idField() + "\"code\":" + code + ",\"message\":" + json(message));
  }

  /** Replies with an SSE stream, one event per JSON object. */
  public RegisteredStub replyEvents(List<String> eventsJson) {
    return send("a2a.stream", idField() + (bare ? "\"bare\":true," : "") + "\"events\":[" + String.join(",", eventsJson) + "]"
        + chunkDelayField(chunkDelay));
  }

  private String idField() {
    return id == null ? "" : "\"id\":" + id + ",";
  }
}
