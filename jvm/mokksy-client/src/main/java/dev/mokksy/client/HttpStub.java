package dev.mokksy.client;

import com.google.gson.JsonObject;
import java.util.Objects;
import java.util.function.Consumer;

/** An HTTP endpoint, e.g. {@code mokksy.get("/health").replyText("ok")}. */
public final class HttpStub extends PlainStub<HttpStub> {
  /** HTTP methods supported by the fluent builder. */
  public enum Method { GET, POST, PUT, PATCH, DELETE, HEAD, OPTIONS }

  HttpStub(MokksyClient server, Method method, String path) {
    super(server, method.name(), path);
  }

  /**
   * Response headers and delay.
   *
   * @param <O> the options type itself
   */
  public abstract static class Headers<O extends Headers<O>> extends ReplyFields<O> {
    private Headers() {}

    /** Adds a response header. */
    public O header(String name, String value) {
      return addHeader(name, value);
    }
  }

  /** Options of {@link #replyStatus}. */
  public static final class StatusOptions extends Headers<StatusOptions> {
    private StatusOptions() {}
  }

  /** Options of {@link #replyText} and {@link #replyJson}. */
  public static final class Options extends Headers<Options> {
    private Options() {}

    /** Sets the status; 200 by default. */
    public Options status(int value) {
      return set("status", value);
    }
  }

  /** A reply field by field; a body is sent as {@code application/json} unless a header says otherwise. */
  public static final class Reply extends Headers<Reply> {
    private Reply() {}

    /** Sets the final HTTP status. */
    public Reply status(int value) {
      return set("status", value);
    }

    /** Sets the response body as text. */
    public Reply body(String value) {
      return set("body", Objects.requireNonNull(value));
    }
  }

  /** Registers the configured response. */
  public RegisteredStub reply(Consumer<? super Reply> configure) {
    var fields = configured(new Reply(), configure);
    if (!fields.has("status") && !fields.has("body") && !fields.has("headers")) {
      throw new IllegalArgumentException("Reply must have a status, body, or header");
    }
    return raw(fields);
  }

  /** Replies with a 200 {@code text/plain} body. */
  public RegisteredStub replyText(String body) {
    return replyText(body, options -> {});
  }

  /** As {@link #replyText(String)}, with options. */
  public RegisteredStub replyText(String body, Consumer<? super Options> configure) {
    var fields = configured(new Options(), configure);
    fields.addProperty("body", Objects.requireNonNull(body));
    fields.addProperty("contentType", "text/plain");
    return raw(fields);
  }

  /** Replies with a 200 {@code application/json} body made from a native value. */
  public RegisteredStub replyJson(Object value) {
    return replyJson(value, options -> {});
  }

  /** As {@link #replyJson(Object)}, with options such as {@code status}. */
  public RegisteredStub replyJson(Object value, Consumer<? super Options> configure) {
    var fields = configured(new Options(), configure);
    fields.add("body", jsonBody(value));
    return raw(fields);
  }

  /** Replies with a status and no body. */
  public RegisteredStub replyStatus(int status) {
    return replyStatus(status, options -> {});
  }

  /** As {@link #replyStatus(int)}, with options. */
  public RegisteredStub replyStatus(int status, Consumer<? super StatusOptions> configure) {
    var fields = configured(new StatusOptions(), configure);
    fields.addProperty("status", status);
    return raw(fields);
  }

  private RegisteredStub raw(JsonObject fields) {
    if (fields.has("status")) {
      var status = fields.get("status").getAsInt();
      requireStatus(status, fields.has("body"));
      if (status == 200) fields.remove("status");
    }
    return answer("raw", fields, Route.SAME);
  }

  private static void requireStatus(int status, boolean hasBody) {
    if (status < 200 || status > 599) throw new IllegalArgumentException("Expected a final HTTP status");
    if (hasBody && (status == 204 || status == 205 || status == 304)) {
      throw new IllegalArgumentException("Status does not permit a response body: " + status);
    }
  }
}
