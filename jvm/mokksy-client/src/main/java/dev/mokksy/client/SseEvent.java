package dev.mokksy.client;

import com.google.gson.JsonObject;
import java.time.Duration;
import java.util.Objects;
import java.util.function.Consumer;

/** The fields of one server-sent event besides its data. */
public final class SseEvent {
  private final JsonObject fields = new JsonObject();

  SseEvent() {}

  /** The {@code event:} name. */
  public SseEvent event(String name) {
    fields.addProperty("event", Objects.requireNonNull(name));
    return this;
  }

  /** The {@code id:} field; an empty one resets the client's last event ID. */
  public SseEvent id(String id) {
    fields.addProperty("id", Objects.requireNonNull(id));
    return this;
  }

  /** The {@code retry:} field, how long the client waits before it reconnects. */
  public SseEvent retry(Duration delay) {
    fields.addProperty("retryMs", Json.millis(delay, "retry"));
    return this;
  }

  /** {@code step} with the fields {@code configure} sets. */
  static JsonObject apply(JsonObject step, Consumer<? super SseEvent> configure) {
    var event = new SseEvent();
    configure.accept(event);
    event.fields.entrySet().forEach(e -> step.add(e.getKey(), e.getValue()));
    return step;
  }
}
