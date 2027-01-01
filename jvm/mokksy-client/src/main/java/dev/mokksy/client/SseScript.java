package dev.mokksy.client;

import com.google.gson.JsonObject;
import java.time.Duration;
import java.util.function.Consumer;

/**
 * Scripted server-sent events: events, comments, errors and raw bytes, each step after its own delay. Strings are sent
 * as text; other values are encoded as JSON. Immutable: every step returns a new script.
 *
 * <pre>{@code
 * new SseScript()
 *     .comment("keep-alive")
 *     .send(Map.of("text", "Hel"), e -> e.event("delta").id("1"))
 *     .sendRaw("data: cut off")   // broken on purpose
 *     .abort();
 * }</pre>
 */
public final class SseScript extends EndedSseScript {

  public SseScript() {
    this(Duration.ZERO);
  }

  /** Creates an empty script with a pause between steps. */
  public SseScript(Duration chunkDelay) {
    this(Steps.empty(chunkDelay));
  }

  private SseScript(Steps steps) {
    super(steps);
  }

  /** Sends an event with {@code data}. */
  public SseScript send(Object data) {
    return send(data, Duration.ZERO);
  }

  /** {@link #send(Object)} after a delay. */
  public SseScript send(Object data, Duration delay) {
    return then(Steps.action("send", data), delay);
  }

  /** Sends an event with its name, ID or retry time. */
  public SseScript send(Object data, Consumer<? super SseEvent> configure) {
    return send(data, Duration.ZERO, configure);
  }

  /** {@link #send(Object, Consumer)} after a delay. */
  public SseScript send(Object data, Duration delay, Consumer<? super SseEvent> configure) {
    return then(SseEvent.apply(Steps.action("send", data), configure), delay);
  }

  /** Sends an event whose data is these bytes. */
  public SseScript sendBytes(byte[] data) {
    return sendBytes(data, Duration.ZERO);
  }

  /** {@link #sendBytes(byte[])} after a delay. */
  public SseScript sendBytes(byte[] data, Duration delay) {
    return then(Steps.action("send", data), delay);
  }

  /** Sends an event whose data is these bytes, with its name, ID or retry time. */
  public SseScript sendBytes(byte[] data, Consumer<? super SseEvent> configure) {
    return sendBytes(data, Duration.ZERO, configure);
  }

  /** {@link #sendBytes(byte[], Consumer)} after a delay. */
  public SseScript sendBytes(byte[] data, Duration delay, Consumer<? super SseEvent> configure) {
    return then(SseEvent.apply(Steps.action("send", data), configure), delay);
  }

  /** Writes {@code data} as it is, outside any event, to break the protocol. */
  public SseScript sendRaw(String data) {
    return sendRaw(data, Duration.ZERO);
  }

  /** {@link #sendRaw(String)} after a delay. */
  public SseScript sendRaw(String data, Duration delay) {
    return then(Steps.action("raw", (Object) data), delay);
  }

  /** As {@link #sendRaw(String)}, with any bytes. */
  public SseScript sendRaw(byte[] data) {
    return sendRaw(data, Duration.ZERO);
  }

  /** {@link #sendRaw(byte[])} after a delay. */
  public SseScript sendRaw(byte[] data, Duration delay) {
    return then(Steps.action("raw", data), delay);
  }

  /** Writes {@code text} as comment lines, such as a keep-alive. */
  public SseScript comment(String text) {
    return comment(text, Duration.ZERO);
  }

  /** {@link #comment(String)} after a delay. */
  public SseScript comment(String text, Duration delay) {
    return then(Steps.action("comment", (Object) text), delay);
  }

  /** Sends an {@code error} event and keeps streaming. */
  public SseScript error(String message) {
    return error(message, Duration.ZERO);
  }

  /** {@link #error(String)} after a delay. */
  public SseScript error(String message, Duration delay) {
    return then(Steps.action("error", (Object) message), delay);
  }

  /** As {@link #error(String)}, with the event's name, ID or retry time. */
  public SseScript error(String message, Consumer<? super SseEvent> configure) {
    return error(message, Duration.ZERO, configure);
  }

  /** {@link #error(String, Consumer)} after a delay. */
  public SseScript error(String message, Duration delay, Consumer<? super SseEvent> configure) {
    return then(SseEvent.apply(Steps.action("error", (Object) message), configure), delay);
  }

  /** Drops the connection mid-body. */
  public EndedSseScript abort() {
    return abort(Duration.ZERO);
  }

  /** {@link #abort()} after a delay. */
  public EndedSseScript abort(Duration delay) {
    return new EndedSseScript(steps.then(Steps.action("abort"), delay));
  }

  private SseScript then(JsonObject step, Duration delay) {
    return new SseScript(steps.then(step, delay));
  }
}
