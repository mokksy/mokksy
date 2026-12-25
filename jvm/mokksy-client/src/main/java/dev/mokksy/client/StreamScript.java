package dev.mokksy.client;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

/**
 * Scripted stream: chunks, errors and aborts, each after its own delay.
 * {@code chunk("{\"n\":1}")} sends the text as is; use {@link #chunkJson} for JSON payloads.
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
