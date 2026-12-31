package dev.mokksy.client.gemini;

import com.google.gson.JsonObject;
import dev.mokksy.client.ChatStub;
import dev.mokksy.client.Match;
import dev.mokksy.client.MokksyClient;
import dev.mokksy.client.ProviderStub.ErrorOptions;
import dev.mokksy.client.ToolCallReply;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Gemini {@code generateContent} / {@code streamGenerateContent} stubs; obtain with {@link Gemini#generateContent()}.
 * {@code replyText} and {@code reply} answer the first, {@code replyStream} the second, {@code replyError} both. A
 * blocked prompt has a {@code blockReason} and no content:
 *
 * <pre>{@code
 * var flash = mokksy.gemini().generateContent().model("gemini-2.0-flash");
 * flash.reply(r -> r.blockReason("SAFETY"));
 * flash.replyStream(List.of(), r -> r.blockReason("SAFETY"));
 * }</pre>
 */
public final class GeminiStub
    extends ChatStub<GeminiStub, GeminiStub.Reply, GeminiStub.StreamReply, ErrorOptions> {
  private String model;

  GeminiStub(MokksyClient server, String models) {
    super(server, models, "gemini.generate",
        new SamplingPaths("/generationConfig/temperature", "/generationConfig/topP",
            "/generationConfig/maxOutputTokens"),
        new MessagePaths("/contents/[role=user]/parts", "/systemInstruction",
            "/contents/*/parts/*/functionResponse/response"),
        false, Reply::new, StreamReply::new, TYPED);
  }

  /** The model of the route, also the {@code modelVersion} of the reply; any model unless set. */
  @Override
  public GeminiStub model(String name) {
    GeminiStub next = copy();
    next.model = Objects.requireNonNull(name);
    return next;
  }

  public GeminiStub topK(double value) { return only("/generationConfig/topK", Match.near(value)); }

  public GeminiStub seed(long value) { return only("/generationConfig/seed", value); }

  /** The history holds a result of the function {@code name}. It stays there on later turns, so consider {@code once()}. */
  public GeminiStub toolResult(String name) {
    return body("/contents/*/parts/*/functionResponse/name", name);
  }

  @Override
  protected void validate(boolean stream, JsonObject fields) {
    var content = fields.has("text") || fields.has("toolCalls") || fields.has("parts")
        || stream && !fields.getAsJsonArray("chunks").isEmpty();
    if (fields.has("blockReason")) {
      if (content) throw new IllegalArgumentException("A blocked prompt has no content");
    } else if (!stream && !content) {
      throw new IllegalArgumentException("Reply needs text, a tool call, a part or a blockReason");
    }
    if (model != null) fields.addProperty("model", model);
  }

  @Override
  protected Route route(boolean stream) {
    return route(stream ? "streamGenerateContent" : "generateContent");
  }

  @Override
  protected Route errorRoute() {
    return route("(generateContent|streamGenerateContent)");
  }

  @Override
  protected boolean errorOffset() {
    return false;
  }

  private Route route(String verb) {
    return new Route(GeminiRoutes.path(path(), model, verb), GeminiRoutes.isRegex(model, verb), List.of());
  }

  /**
   * What a Gemini reply adds.
   *
   * @param <O> the reply type itself
   */
  public abstract static class Fields<O extends Fields<O>> extends ToolCallReply<O> {
    private Fields() {}

    /** Adds a raw {@code Part}, sent before the text, e.g. {@code inlineData} or a {@code thoughtSignature}. */
    public O part(Map<String, ?> part) { return add("parts", Objects.requireNonNull(part)); }

    /** {@code usageMetadata} fields that replace the computed counts, e.g. {@code Map.of("thoughtsTokenCount", 12)}. */
    public O usage(Map<String, ? extends Number> usage) {
      usage.forEach((name, count) -> {
        var value = count.doubleValue();
        if (!(value >= 0 && value == Math.rint(value) && Double.isFinite(value))) {
          throw new IllegalArgumentException(name + " must be a non-negative whole number, got " + count);
        }
      });
      return set("usage", usage);
    }

    /** Adds a {@code SafetyRating} to the candidate, or to {@code promptFeedback} of a blocked prompt. */
    public O safetyRating(String category, String probability) {
      return add("safetyRatings", Map.of("category", category, "probability", probability));
    }

    public O finishReason(String value) { return set("finishReason", Objects.requireNonNull(value)); }

    public O messageId(String value) { return set("messageId", Objects.requireNonNull(value)); }

    /** Blocks the prompt: no candidates; {@code promptFeedback.blockReason} is set, e.g. {@code SAFETY}. */
    public O blockReason(String value) { return set("blockReason", Objects.requireNonNull(value)); }
  }

  /** A whole Gemini reply. */
  public static final class Reply extends Fields<Reply> {
    private Reply() {}

    /** Sets the reply text, once. */
    public Reply text(String value) {
      if (has("text")) throw new IllegalStateException("The reply already has a text");
      return set("text", Objects.requireNonNull(value));
    }
  }

  /** Options of a streamed Gemini reply. */
  public static final class StreamReply extends Fields<StreamReply> {
    private StreamReply() {}

    /** Sets the delay between chunks. */
    public StreamReply chunkDelay(Duration value) { return millis("chunkDelayMs", value); }
  }
}
