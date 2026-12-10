package dev.mokksy.client.genai;

import dev.mokksy.client.MokksyServer;
import dev.mokksy.client.RegisteredStub;
import dev.mokksy.client.Stub;

import java.time.Duration;
import java.util.List;

/**
 * Gemini {@code generateContent} / {@code streamGenerateContent} stubs. The route embeds project, location and
 * model, so pass the concrete path (see {@link #vertexPath}).
 */
public final class GenaiStub extends Stub<GenaiStub> {
  private String finishReason;
  private String modelVersion;
  private Duration chunkDelay = Duration.ZERO;

  GenaiStub(MokksyServer server, String path) {
    super(server, path);
  }

  /** Vertex AI route, e.g. {@code /v1beta1/projects/p/locations/l/publishers/google/models/m:generateContent}. */
  public static String vertexPath(String apiVersion, String project, String location, String model, String action) {
    return "/" + apiVersion + "/projects/" + project + "/locations/" + location + "/publishers/google/models/" + model + ":" + action;
  }

  public GenaiStub temperature(double v) { return matchNear("/generationConfig/temperature", v); }
  public GenaiStub topP(double v) { return matchNear("/generationConfig/topP", v); }
  public GenaiStub topK(double v) { return matchNear("/generationConfig/topK", v); }
  public GenaiStub seed(long v) { return matchEquals("/generationConfig/seed", String.valueOf(v)); }
  public GenaiStub maxOutputTokens(long v) { return matchEquals("/generationConfig/maxOutputTokens", String.valueOf(v)); }
  public GenaiStub systemMessageContains(String text) { return matchContains("/systemInstruction", text); }
  public GenaiStub userMessageContains(String text) { return matchContains("/contents/[role=user]/parts", text); }

  public GenaiStub finishReason(String v) { this.finishReason = v; return this; }
  public GenaiStub modelVersion(String v) { this.modelVersion = v; return this; }
  public GenaiStub delayBetweenChunks(Duration v) { this.chunkDelay = v; return this; }

  public RegisteredStub replyText(String text) {
    return send("genai.generate", "\"text\":" + json(text) + extras());
  }

  public RegisteredStub replyStream(List<String> chunks) {
    var arr = json(chunks);
    return send("genai.generate.stream", "\"chunks\":" + arr + extras() + ",\"chunkDelayMs\":" + chunkDelay.toMillis());
  }

  private String extras() {
    return (finishReason == null ? "" : ",\"finishReason\":" + json(finishReason))
        + (modelVersion == null ? "" : ",\"model\":" + json(modelVersion));
  }
}
