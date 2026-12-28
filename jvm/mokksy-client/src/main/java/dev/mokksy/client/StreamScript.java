package dev.mokksy.client;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;

/**
 * Scripted stream: chunks, errors and aborts, each after its own delay.
 * {@code chunk("{\"n\":1}")} sends the text as is; use {@link #chunkJson} for JSON payloads.
 *
 * <p>On a WebSocket a chunk is a text frame, {@link #chunkBytes} a binary one, {@link #close} sends the close frame
 * and {@link #error} is rejected:
 *
 * <pre>{@code
 * new StreamScript().chunk("hello").chunkBytes(audio).close(1000, "done", Duration.ZERO)
 * }</pre>
 */
public final class StreamScript {
  private final List<String> steps = new ArrayList<>();

  /** Sends {@code data} (SSE {@code data:} line, NDJSON line or raw bytes, depending on the framing). */
  public StreamScript chunk(String data) {
    return chunk(data, Duration.ZERO);
  }

  public StreamScript chunk(String data, Duration delay) {
    return step("\"action\":\"chunk\",\"data\":" + Json.str(data), delay);
  }

  /** Sends a JSON literal such as {@code {"n":1}} without re-quoting it. */
  public StreamScript chunkJson(String jsonLiteral, Duration delay) {
    return step("\"action\":\"chunk\",\"data\":" + jsonLiteral, delay);
  }

  /** Sends {@code data} as it is; a binary frame on a WebSocket. */
  public StreamScript chunkBytes(byte[] data) {
    return chunkBytes(data, Duration.ZERO);
  }

  public StreamScript chunkBytes(byte[] data, Duration delay) {
    return step("\"action\":\"chunk\",\"dataBase64\":" + Json.str(Base64.getEncoder().encodeToString(data)), delay);
  }

  /** Closes a WebSocket without a code; later steps are never sent. HTTP streams reject it. */
  public StreamScript close(Duration delay) {
    return step("\"action\":\"close\"", delay);
  }

  /** Closes a WebSocket with a code and reason. */
  public StreamScript close(int code, String reason, Duration delay) {
    return step("\"action\":\"close\",\"code\":" + code + ",\"reason\":" + Json.str(reason), delay);
  }

  /** Sends an error frame (SSE {@code event: error}) and keeps streaming. */
  public StreamScript error(String message, Duration delay) {
    return step("\"action\":\"error\",\"data\":" + Json.str(message), delay);
  }

  /** Drops the connection mid-body; later steps are never sent. */
  public StreamScript abort(Duration delay) {
    return step("\"action\":\"abort\"", delay);
  }

  private StreamScript step(String member, Duration delay) {
    steps.add("{" + member + (delay.toMillis() != 0 ? ",\"delayMs\":" + delay.toMillis() : "") + "}");
    return this;
  }

  String stepsJson() {
    return "[" + String.join(",", steps) + "]";
  }
}
