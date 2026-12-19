package dev.mokksy.client.gemini;

import dev.mokksy.client.MokksyServer;
import dev.mokksy.client.RegisteredStub;
import dev.mokksy.client.Stub;

import java.time.Duration;
import java.util.List;
import java.util.ArrayList;

/**
 * Gemini {@code generateContent} / {@code streamGenerateContent} stubs. Obtain by model with
 * {@link Gemini#model(String)}, or with a concrete path (see {@link #vertexPath}) that already names the action.
 */
public final class GeminiStub extends Stub<GeminiStub> {
  private String finishReason;
  private String modelVersion;
  private Duration chunkDelay = Duration.ZERO;
  private final boolean byModel;
  private final List<String> toolCalls = new ArrayList<>();
  private final List<String> parts = new ArrayList<>();
  private final List<String> safetyRatings = new ArrayList<>();
  private String usage;

  GeminiStub(MokksyServer server, String path) {
    super(server, path);
    this.byModel = false;
  }

  GeminiStub(MokksyServer server, String path, String model) {
    super(server, path);
    this.byModel = true;
    this.modelVersion = model;
  }

  /** Vertex AI route, e.g. {@code /v1beta1/projects/p/locations/l/publishers/google/models/m:generateContent}. */
  public static String vertexPath(String apiVersion, String project, String location, String model, String action) {
    return "/" + apiVersion + "/projects/" + project + "/locations/" + location + "/publishers/google/models/" + model + ":" + action;
  }

  public GeminiStub temperature(double v) { return matchNear("/generationConfig/temperature", v); }
  public GeminiStub topP(double v) { return matchNear("/generationConfig/topP", v); }
  public GeminiStub topK(double v) { return matchNear("/generationConfig/topK", v); }
  public GeminiStub seed(long v) { return matchEquals("/generationConfig/seed", String.valueOf(v)); }
  public GeminiStub maxOutputTokens(long v) { return matchEquals("/generationConfig/maxOutputTokens", String.valueOf(v)); }
  public GeminiStub systemMessageContains(String text) { return matchContains("/systemInstruction", text); }
  public GeminiStub userMessageContains(String text) { return matchContains("/contents/[role=user]/parts", text); }

  /** The history holds a result of the function {@code name}. It stays there on later turns, so consider {@code once()}. */
  public GeminiStub toolResult(String name) {
    return matchEquals("/contents/*/parts/*/functionResponse/name", json(name));
  }

  /** The history holds a function result containing {@code text}. */
  public GeminiStub toolResultContains(String text) {
    return matchContains("/contents/*/parts/*/functionResponse/response", text);
  }

  /** {@code usageMetadata} fields that replace the computed counts, e.g. {@code usage("{\"thoughtsTokenCount\":12}")}. */
  public GeminiStub usage(String usageJson) { this.usage = usageJson; return this; }

  /** Adds a {@code SafetyRating} to the candidate, or to {@code promptFeedback} of a blocked prompt. */
  public GeminiStub safetyRating(String category, String probability) {
    safetyRatings.add("{\"category\":" + json(category) + ",\"probability\":" + json(probability) + "}");
    return this;
  }

  /** Adds a raw {@code Part} object, sent before the text, e.g. {@code inlineData} or a {@code thoughtSignature}. */
  public GeminiStub part(String partJson) { parts.add(partJson); return this; }

  public GeminiStub finishReason(String v) { this.finishReason = v; return this; }
  public GeminiStub modelVersion(String v) { this.modelVersion = v; return this; }
  public GeminiStub delayBetweenChunks(Duration v) { this.chunkDelay = v; return this; }

  /** Adds a function call with JSON object arguments, e.g. {@code toolCall("weather", "{}")}. */
  public GeminiStub toolCall(String name, String argumentsJson) {
    toolCalls.add("{\"name\":" + json(name) + ",\"arguments\":" + argumentsJson + "}");
    return this;
  }

  /** Replies with the calls added by {@link #toolCall(String, String)}. */
  public RegisteredStub replyToolCalls() {
    if (toolCalls.isEmpty()) throw new IllegalStateException("call toolCall(...) before replyToolCalls()");
    return send("gemini.generate", extras().substring(1), suffix(":generateContent"), 0);
  }

  public RegisteredStub replyText(String text) {
    return send("gemini.generate", "\"text\":" + json(text) + extras(), suffix(":generateContent"), 0);
  }

  /** Replies with the parts added by {@link #part(String)}. */
  public RegisteredStub replyParts() {
    if (parts.isEmpty()) throw new IllegalStateException("call part(...) before replyParts()");
    return send("gemini.generate", extras().substring(1), suffix(":generateContent"), 0);
  }

  /** Blocks the prompt: no candidates, only {@code promptFeedback.blockReason}, e.g. {@code SAFETY}. */
  public RegisteredStub replyBlocked(String blockReason) {
    return send("gemini.generate", "\"blockReason\":" + json(blockReason) + extras(), suffix(":generateContent"), 0);
  }

  /** {@link #replyBlocked} for {@code streamGenerateContent}. */
  public RegisteredStub replyBlockedStream(String blockReason) {
    return send("gemini.generate.stream", "\"blockReason\":" + json(blockReason) + extras() + chunkDelayField(chunkDelay),
        suffix(":streamGenerateContent"), 0);
  }

  /** Answers {@code countTokens}. */
  public RegisteredStub replyTokenCount(long totalTokens) {
    return tokenCount("{\"totalTokens\":" + totalTokens + "}");
  }

  /** As {@link #replyTokenCount(long)}, with the cached part of the total. */
  public RegisteredStub replyTokenCount(long totalTokens, long cachedContentTokenCount) {
    return tokenCount("{\"totalTokens\":" + totalTokens + ",\"cachedContentTokenCount\":" + cachedContentTokenCount + "}");
  }

  private RegisteredStub tokenCount(String body) {
    return send("raw", rawFields(200, body, "application/json", java.util.Map.of()), suffix(":countTokens"), 0);
  }

  /** Answers {@code generateContent} and its stream; priority 1 wins against an equally specific reply. */
  @Override
  public RegisteredStub replyError(int status, String body, String contentType) {
    // only this reply needs a regex path: an exact path ranks above a regex one
    suffixIsRegex(byModel);
    try {
      return send("raw", rawFields(status, body, contentType, java.util.Map.of()), suffix(":(generateContent|streamGenerateContent)"), 1);
    } finally {
      suffixIsRegex(false);
    }
  }

  public RegisteredStub replyStream(List<String> chunks) {
    var arr = json(chunks);
    return send("gemini.generate.stream", "\"chunks\":" + arr + extras() + chunkDelayField(chunkDelay),
        suffix(":streamGenerateContent"), 0);
  }

  private String suffix(String action) { return byModel ? action : ""; }

  private String extras() {
    return (toolCalls.isEmpty() ? "" : ",\"toolCalls\":[" + String.join(",", toolCalls) + "]")
        + (parts.isEmpty() ? "" : ",\"parts\":[" + String.join(",", parts) + "]")
        + (safetyRatings.isEmpty() ? "" : ",\"safetyRatings\":[" + String.join(",", safetyRatings) + "]")
        + (usage == null ? "" : ",\"usage\":" + usage)
        + (finishReason == null ? "" : ",\"finishReason\":" + json(finishReason))
        + (modelVersion == null ? "" : ",\"model\":" + json(modelVersion));
  }
}
