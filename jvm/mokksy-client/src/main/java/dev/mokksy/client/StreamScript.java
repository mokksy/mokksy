package dev.mokksy.client;

import com.google.gson.JsonObject;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;

/**
 * Scripted stream: messages, errors and how it ends, each step after its own delay. Strings are sent as text; other
 * values are encoded as JSON. Immutable: every step returns a new script.
 *
 * <p>On a WebSocket {@code send} is a text frame, {@link #sendBytes} a binary one, {@code close} sends the close frame
 * and {@code error} is rejected:
 *
 * <pre>{@code
 * new StreamScript().send("hello").sendBytes(audio).close(1000, "done")
 * }</pre>
 */
public final class StreamScript extends EndedScript {

  public StreamScript() {
    this(Duration.ZERO);
  }

  /** Creates an empty script with a pause between steps. */
  public StreamScript(Duration chunkDelay) {
    this(List.of(), chunkDelay);
    Json.millis(chunkDelay, "chunkDelay");
  }

  private StreamScript(List<JsonObject> steps, Duration chunkDelay) {
    super(steps, chunkDelay);
  }

  /** Sends {@code data}: an SSE {@code data:} line, an NDJSON line or raw bytes, depending on the framing. */
  public StreamScript send(Object data) {
    return send(data, Duration.ZERO, null);
  }

  /** Sends {@code data} after a delay. */
  public StreamScript send(Object data, Duration delay) {
    return send(data, delay, null);
  }

  /** Sends {@code data} with an SSE event name. */
  public StreamScript send(Object data, String event) {
    return send(data, Duration.ZERO, event);
  }

  /** Sends {@code data} after a delay, with an SSE event name. */
  public StreamScript send(Object data, Duration delay, String event) {
    var step = action("send");
    step.add("data", Json.GSON.toJsonTree(data));
    if (event != null) step.addProperty("event", event);
    return then(step, delay);
  }

  /** Sends {@code data} as it is; a binary frame on a WebSocket. */
  public StreamScript sendBytes(byte[] data) {
    return sendBytes(data, Duration.ZERO);
  }

  /** {@link #sendBytes(byte[])} after a delay. */
  public StreamScript sendBytes(byte[] data, Duration delay) {
    var step = action("send");
    step.addProperty("dataBase64", Base64.getEncoder().encodeToString(data));
    return then(step, delay);
  }

  /** Sends an error frame (SSE {@code event: error}) and keeps streaming. */
  public StreamScript error(String message) {
    return error(message, Duration.ZERO);
  }

  /** {@link #error(String)} after a delay. */
  public StreamScript error(String message, Duration delay) {
    var step = action("error");
    step.addProperty("data", message);
    return then(step, delay);
  }

  /** Closes a WebSocket without a code. HTTP streams reject it. */
  public EndedScript close() {
    return close(Duration.ZERO);
  }

  /** {@link #close()} after a delay. */
  public EndedScript close(Duration delay) {
    return end(action("close"), delay);
  }

  /** Closes a WebSocket with a code and reason. */
  public EndedScript close(int code, String reason) {
    return close(code, reason, Duration.ZERO);
  }

  /** {@link #close(int, String)} after a delay. */
  public EndedScript close(int code, String reason, Duration delay) {
    var step = action("close");
    step.addProperty("code", code);
    if (reason != null) step.addProperty("reason", reason);
    return end(step, delay);
  }

  /** Drops the connection mid-body. */
  public EndedScript abort() {
    return abort(Duration.ZERO);
  }

  /** {@link #abort()} after a delay. */
  public EndedScript abort(Duration delay) {
    return end(action("abort"), delay);
  }

  private static JsonObject action(String name) {
    var step = new JsonObject();
    step.addProperty("action", name);
    return step;
  }

  private StreamScript then(JsonObject step, Duration delay) {
    Json.putMillis(step, "delayMs", delay);
    var next = new ArrayList<>(steps);
    next.add(step);
    return new StreamScript(next, chunkDelay);
  }

  private EndedScript end(JsonObject step, Duration delay) {
    return new EndedScript(then(step, delay).steps, chunkDelay);
  }
}
