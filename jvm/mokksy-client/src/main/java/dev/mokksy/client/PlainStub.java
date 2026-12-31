package dev.mokksy.client;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.time.Duration;
import java.util.Objects;
import java.util.function.Consumer;

/**
 * A stub whose {@code replyError} is an ordinary HTTP response.
 *
 * @param <S> the builder itself
 */
public abstract class PlainStub<S extends PlainStub<S>> extends Stub<S> {
  protected PlainStub(MokksyClient server, String method, String path) {
    super(server, method, path);
  }

  /** A JSON value as a reply body: an object or array as it is, anything else as its JSON text. */
  static JsonElement jsonBody(Object value) {
    var element = Json.GSON.toJsonTree(value);
    var text = Json.GSON.toJson(element);
    return element.isJsonArray() || element.isJsonObject() ? element : Json.GSON.toJsonTree(text);
  }

  /** The fields of a plain error reply: exactly one of {@code message} or {@code json}. */
  public static final class HttpError extends ReplyFields<HttpError> {
    private HttpError() {}

    /** Sends the body as {@code text/plain}. */
    public HttpError message(String value) {
      if (has("body")) throw new IllegalArgumentException("replyError takes one of message or json");
      set("contentType", "text/plain");
      return set("body", Objects.requireNonNull(value));
    }

    /** Sends a native value as an {@code application/json} body. */
    public HttpError json(Object value) {
      if (has("body")) throw new IllegalArgumentException("replyError takes one of message or json");
      return set("body", jsonBody(value));
    }

    /** Sets the retry-after header, rounded up to seconds. */
    public HttpError retryAfter(Duration value) {
      return retryAfterHeader(value);
    }
  }

  /** Answers with a text error; priority 1 wins against an equally specific reply. */
  public RegisteredStub replyError(int status, String message) {
    return replyError(status, error -> error.message(message));
  }

  /**
   * Answers with an error.
   *
   * <pre>{@code
   * mokksy.post("/orders").replyError(409, e -> e.json(Map.of("code", "conflict")));
   * }</pre>
   */
  public RegisteredStub replyError(int status, Consumer<? super HttpError> configure) {
    var fields = new JsonObject();
    fields.addProperty("status", requireErrorStatus(status));
    var error = configured(new HttpError(), configure);
    if (!error.has("body")) {
      throw new IllegalArgumentException("replyError takes one of message or json");
    }
    error.entrySet().forEach(e -> fields.add(e.getKey(), e.getValue()));
    return answerError("raw", fields, Route.SAME, false);
  }
}
