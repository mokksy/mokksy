package dev.mokksy.client;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.time.Duration;
import java.util.Objects;
import java.util.function.Consumer;

/**
 * The members of one reply, filled in the lambda of a {@code reply*} method. Every setter validates at once, so a
 * rejected value reaches no server.
 *
 * @param <O> the options type itself
 */
public abstract class ReplyFields<O extends ReplyFields<O>> {
  private final JsonObject fields = new JsonObject();

  protected ReplyFields() {}

  /** Delays the reply by a whole number of milliseconds. */
  public O delay(Duration value) {
    return millis("delayMs", value);
  }

  @SuppressWarnings("unchecked")
  private O self() {
    return (O) this;
  }

  /** Sets a member to the JSON form of a native value. */
  protected final O set(String name, Object value) {
    fields.add(name, Json.GSON.toJsonTree(value));
    return self();
  }

  /** As {@link #set}, but {@code null} leaves the member out. */
  protected final O setOrOmit(String name, Object value) {
    if (value != null) return set(name, value);
    fields.remove(name);
    return self();
  }

  /** Sets the reply text, which may be given only once. */
  protected final O textOnce(String value) {
    if (has("text")) throw new IllegalStateException("The reply already has a text");
    return set("text", Objects.requireNonNull(value));
  }

  /** Sets a member to a duration in milliseconds. */
  protected final O millis(String name, Duration value) {
    Json.putMillis(fields, name, value);
    return self();
  }

  /** Appends the JSON form of a native value to the array member {@code name}. */
  protected final O add(String name, Object value) {
    if (!fields.has(name)) fields.add(name, new JsonArray());
    fields.getAsJsonArray(name).add(Json.GSON.toJsonTree(value));
    return self();
  }

  /** Adds a response header. */
  protected final O addHeader(String name, String value) {
    if (!fields.has("headers")) fields.add("headers", new JsonObject());
    fields.getAsJsonObject("headers").addProperty(Objects.requireNonNull(name), Objects.requireNonNull(value));
    return self();
  }

  /** The {@code retry-after} header, in whole seconds rounded up. */
  protected final O retryAfterHeader(Duration value) {
    var millis = Json.millis(value, "retryAfter");
    return addHeader("retry-after", Long.toString(millis / 1000 + (millis % 1000 == 0 ? 0 : 1)));
  }

  protected final boolean has(String name) {
    return fields.has(name);
  }

  /** The members {@code configure} sets on {@code options}, after those it already has. */
  static <O extends ReplyFields<O>> JsonObject configure(O options, Consumer<? super O> configure) {
    configure.accept(options);
    return ((ReplyFields<O>) options).fields;
  }

  static JsonElement tree(Object value) {
    return Json.GSON.toJsonTree(value);
  }
}
