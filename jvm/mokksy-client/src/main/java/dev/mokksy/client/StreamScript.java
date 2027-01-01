package dev.mokksy.client;

import com.google.gson.JsonObject;
import java.time.Duration;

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
    this(Steps.empty(chunkDelay));
  }

  private StreamScript(Steps steps) {
    super(steps);
  }

  /** Sends {@code data}: an NDJSON line or raw bytes, depending on the framing. */
  public StreamScript send(Object data) {
    return send(data, Duration.ZERO);
  }

  /** Sends {@code data} after a delay. */
  public StreamScript send(Object data, Duration delay) {
    return then(Steps.action("send", data), delay);
  }

  /** Sends {@code data} as it is; a binary frame on a WebSocket. */
  public StreamScript sendBytes(byte[] data) {
    return sendBytes(data, Duration.ZERO);
  }

  /** {@link #sendBytes(byte[])} after a delay. */
  public StreamScript sendBytes(byte[] data, Duration delay) {
    return then(Steps.action("send", data), delay);
  }

  /** Writes {@code data} without the framing, to break the protocol. A WebSocket rejects it. */
  public StreamScript sendRaw(String data) {
    return sendRaw(data, Duration.ZERO);
  }

  /** {@link #sendRaw(String)} after a delay. */
  public StreamScript sendRaw(String data, Duration delay) {
    return then(Steps.action("raw", (Object) data), delay);
  }

  /** As {@link #sendRaw(String)}, with any bytes. */
  public StreamScript sendRaw(byte[] data) {
    return sendRaw(data, Duration.ZERO);
  }

  /** {@link #sendRaw(byte[])} after a delay. */
  public StreamScript sendRaw(byte[] data, Duration delay) {
    return then(Steps.action("raw", data), delay);
  }

  /** Sends an error message and keeps streaming. A WebSocket rejects it. */
  public StreamScript error(String message) {
    return error(message, Duration.ZERO);
  }

  /** {@link #error(String)} after a delay. */
  public StreamScript error(String message, Duration delay) {
    return then(Steps.action("error", (Object) message), delay);
  }

  /** Closes a WebSocket without a code. HTTP streams reject it. */
  public EndedScript close() {
    return close(Duration.ZERO);
  }

  /** {@link #close()} after a delay. */
  public EndedScript close(Duration delay) {
    return end(Steps.action("close"), delay);
  }

  /** Closes a WebSocket with a code and reason. */
  public EndedScript close(int code, String reason) {
    return close(code, reason, Duration.ZERO);
  }

  /** {@link #close(int, String)} after a delay. */
  public EndedScript close(int code, String reason, Duration delay) {
    var step = Steps.action("close");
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
    return end(Steps.action("abort"), delay);
  }

  private StreamScript then(JsonObject step, Duration delay) {
    return new StreamScript(steps.then(step, delay));
  }

  private EndedScript end(JsonObject step, Duration delay) {
    return new EndedScript(steps.then(step, delay));
  }
}
