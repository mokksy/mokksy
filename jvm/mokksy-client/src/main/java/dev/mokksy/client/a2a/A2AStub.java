package dev.mokksy.client.a2a;

import com.google.gson.JsonObject;
import dev.mokksy.client.MokksyClient;
import dev.mokksy.client.PlainStub;
import dev.mokksy.client.RegisteredStub;
import dev.mokksy.client.ReplyFields;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/**
 * A2A stubs: JSON-RPC 2.0 posted to {@code /}. Method names and payloads are yours, so both A2A 0.3.0
 * ({@code message/send}) and 1.0.0 ({@code SendMessage}) can be mocked. Results and events are native values.
 *
 * <pre>{@code
 * mokksy.a2a().method("SendMessage").replyResult(Map.of("id", "t1"));
 * }</pre>
 *
 * @see <a href="https://a2a-protocol.org/latest/specification/">A2A specification</a>
 */
public final class A2AStub extends PlainStub<A2AStub> {
  /** Use {@link MokksyClient#a2a()}. */
  public A2AStub(MokksyClient server, String path) {
    super(server, "POST", path);
  }

  public A2AStub method(String value) { return body("/method", value); }

  /**
   * A reply in a JSON-RPC envelope.
   *
   * @param <O> the options type itself
   */
  public abstract static class Envelope<O extends Envelope<O>> extends ReplyFields<O> {
    private Envelope() {}

    /** Pins the response {@code id}; by default the request id is echoed. */
    public O responseId(String value) { return setOrOmit("id", value); }

    /** As {@link #responseId(String)}. */
    public O responseId(long value) { return set("id", value); }
  }

  /** Options of a whole reply. */
  public static final class Options extends Envelope<Options> {
    private Options() {}
  }

  /** Options of a streamed reply. */
  public static final class StreamOptions extends Envelope<StreamOptions> {
    private StreamOptions() {}

    /** Sets the delay between events. */
    public StreamOptions chunkDelay(Duration value) { return millis("chunkDelayMs", value); }
  }

  /** Options of a stream without the JSON-RPC envelope. */
  public static final class BareOptions extends ReplyFields<BareOptions> {
    private BareOptions() {}

    /** Sets the delay between events. */
    public BareOptions chunkDelay(Duration value) { return millis("chunkDelayMs", value); }
  }

  public RegisteredStub replyResult(Object result) {
    return replyResult(result, options -> {});
  }

  public RegisteredStub replyResult(Object result, Consumer<? super Options> configure) {
    var fields = configured(new Options(), configure);
    fields.add("result", tree(result));
    return answer("a2a.result", fields, Route.SAME);
  }

  public RegisteredStub replyRpcError(int code, String message) {
    return replyRpcError(code, message, options -> {});
  }

  public RegisteredStub replyRpcError(int code, String message, Consumer<? super Options> configure) {
    var fields = configured(new Options(), configure);
    error(fields, code, message);
    return answer("a2a.error", fields, Route.SAME);
  }

  /** Streams one JSON-RPC result per SSE event. */
  public RegisteredStub replyEvents(List<?> events) {
    return replyEvents(events, options -> {});
  }

  public RegisteredStub replyEvents(List<?> events, Consumer<? super StreamOptions> configure) {
    return stream(configured(new StreamOptions(), configure), events);
  }

  /** Streams the events, then a JSON-RPC error that ends the stream. */
  public RegisteredStub replyEventsThenError(List<?> events, int code, String message) {
    return replyEventsThenError(events, code, message, options -> {});
  }

  public RegisteredStub replyEventsThenError(List<?> events, int code, String message,
      Consumer<? super StreamOptions> configure) {
    var fields = configured(new StreamOptions(), configure);
    var error = new JsonObject();
    error(error, code, message);
    fields.add("error", error);
    return stream(fields, events);
  }

  /** Streams unwrapped events, for the HTTP+JSON binding. */
  public RegisteredStub replyBareEvents(List<?> events) {
    return replyBareEvents(events, options -> {});
  }

  public RegisteredStub replyBareEvents(List<?> events, Consumer<? super BareOptions> configure) {
    var fields = configured(new BareOptions(), configure);
    fields.addProperty("bare", true);
    return stream(fields, events);
  }

  private RegisteredStub stream(JsonObject fields, List<?> events) {
    fields.add("events", tree(List.copyOf(events)));
    return answer("a2a.stream", fields, Route.SAME);
  }

  private static void error(JsonObject target, int code, String message) {
    target.addProperty("code", code);
    target.addProperty("message", message);
  }
}
