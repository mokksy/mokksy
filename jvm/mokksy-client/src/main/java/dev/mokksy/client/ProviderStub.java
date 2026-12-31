package dev.mokksy.client;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * A stub of a provider's endpoint; {@code replyError} sends that provider's error body. A custom body, such as an
 * OpenAI {@code code}, needs a plain HTTP stub with matchers at least as specific as the reply it competes with.
 *
 * @param <S> the builder itself
 * @param <E> the options of {@code replyError}
 */
public abstract class ProviderStub<S extends ProviderStub<S, E>, E extends ReplyFields<E>> extends Stub<S> {
  /** Options of a provider whose errors have a {@code type}. */
  protected static final Supplier<ErrorOptions> TYPED = ErrorOptions::new;
  /** Options of Ollama, whose errors have no {@code type}. */
  protected static final Supplier<OllamaError> UNTYPED = OllamaError::new;

  private final String provider;
  private final Supplier<E> errorOptions;

  protected ProviderStub(MokksyClient server, String path, String provider, Supplier<E> errorOptions) {
    super(server, "POST", path);
    this.provider = provider;
    this.errorOptions = errorOptions;
  }

  /** The prefix of the reply kinds, such as {@code openai}. */
  protected final String provider() {
    return provider;
  }

  /** Answers with the provider's error; priority 1 wins against an equally specific reply. */
  public RegisteredStub replyError(int status, String message) {
    return replyError(status, message, options -> {});
  }

  /** As {@link #replyError(int, String)}, with options such as {@code retryAfter}. */
  public RegisteredStub replyError(int status, String message, Consumer<? super E> configure) {
    var fields = new JsonObject();
    fields.addProperty("status", requireErrorStatus(status));
    fields.addProperty("message", Objects.requireNonNull(message));
    configured(errorOptions.get(), configure).entrySet().forEach(e -> fields.add(e.getKey(), e.getValue()));
    return answerError(provider + ".error", fields, errorRoute(), errorOffset());
  }

  /** The route an error answers, when it is not the builder's own. */
  protected Route errorRoute() {
    return Route.SAME;
  }

  /** Whether the replies of this endpoint carry a {@code stream} condition. */
  protected boolean errorOffset() {
    return false;
  }

  /** The vectors of an embeddings reply, one per input. */
  protected static JsonArray embeddings(List<float[]> vectors) {
    if (vectors.isEmpty()) throw new IllegalArgumentException("At least one embedding vector is required");
    var rows = new JsonArray();
    for (var vector : vectors) {
      var row = new JsonArray();
      for (var value : Objects.requireNonNull(vector, "Embedding vectors cannot be null")) {
        if (!Float.isFinite(value)) throw new IllegalArgumentException("Embedding values must be finite");
        row.add(value);
      }
      rows.add(row);
    }
    return rows;
  }

  /**
   * What the {@code replyError} options of every provider take.
   *
   * @param <O> the options type itself
   */
  public abstract static class RetryOptions<O extends RetryOptions<O>> extends ReplyFields<O> {
    private RetryOptions() {}

    /** Sets the retry-after header, rounded up to seconds. */
    public O retryAfter(Duration value) {
      return retryAfterHeader(value);
    }
  }

  /** Options of a provider error reply. */
  public static final class ErrorOptions extends RetryOptions<ErrorOptions> {
    private ErrorOptions() {}

    /** Sets the provider error type. */
    public ErrorOptions type(String value) {
      return set("type", Objects.requireNonNull(value));
    }
  }

  /** Options of an Ollama error reply. */
  public static final class OllamaError extends RetryOptions<OllamaError> {
    private OllamaError() {}
  }
}
