package dev.mokksy.client.gemini;

import com.google.gson.JsonObject;
import dev.mokksy.client.MokksyClient;
import dev.mokksy.client.RegisteredStub;
import dev.mokksy.client.ReplyOptions;
import java.util.function.Consumer;

/**
 * Gemini {@code countTokens}; obtain with {@link Gemini#countTokens()}.
 *
 * <pre>{@code
 * mokksy.gemini().countTokens().model("gemini-2.0-flash").reply(42);
 * }</pre>
 */
public final class GeminiCountTokensStub extends GeminiModelStub<GeminiCountTokensStub> {
  GeminiCountTokensStub(MokksyClient server, String models) {
    super(server, models, "countTokens");
  }

  public RegisteredStub reply(long totalTokens) {
    return reply(totalTokens, options -> {});
  }

  public RegisteredStub reply(long totalTokens, Consumer<? super ReplyOptions> configure) {
    return send(count("totalTokens", totalTokens, new JsonObject()), configure);
  }

  /** As {@link #reply(long)}, with the cached part of the total. */
  public RegisteredStub reply(long totalTokens, long cachedContentTokenCount) {
    return reply(totalTokens, cachedContentTokenCount, options -> {});
  }

  public RegisteredStub reply(long totalTokens, long cachedContentTokenCount,
      Consumer<? super ReplyOptions> configure) {
    var body = count("totalTokens", totalTokens, new JsonObject());
    return send(count("cachedContentTokenCount", cachedContentTokenCount, body), configure);
  }

  private static JsonObject count(String name, long value, JsonObject body) {
    if (value < 0) throw new IllegalArgumentException(name + " must be non-negative, got " + value);
    body.addProperty(name, value);
    return body;
  }

  private RegisteredStub send(JsonObject body, Consumer<? super ReplyOptions> configure) {
    var fields = options(configure);
    fields.addProperty("body", body.toString());
    return answer("raw", fields, modelRoute());
  }
}
