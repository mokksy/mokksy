package dev.mokksy.client.ollama;

import dev.mokksy.client.MokksyServer;
import dev.mokksy.client.RegisteredStub;
import dev.mokksy.client.Stub;
import java.time.Duration;
import java.util.List;
import java.util.Map;

/**
 * Shared matchers and replies of the Ollama {@code /api/chat} and {@code /api/generate} stubs (streams as NDJSON).
 * Use {@link OllamaChatStub}, {@link OllamaGenerateStub} or, for {@code /api/embed}, {@link OllamaEmbedStub}.
 */
public abstract class OllamaStub<S extends OllamaStub<S>> extends Stub<S> {
  private final String kind;
  private Duration chunkDelay = Duration.ZERO;

  OllamaStub(MokksyServer server, String path, String kind) {
    super(server, path);
    this.kind = kind;
  }

  public S model(String v) { return matchEquals("/model", json(v)); }
  public S temperature(double v) { return matchNear("/options/temperature", v); }
  public S seed(int v) { return matchEquals("/options/seed", String.valueOf(v)); }
  public S topP(double v) { return matchNear("/options/top_p", v); }
  public S topK(int v) { return matchEquals("/options/top_k", String.valueOf(v)); }
  public S maxOutputTokens(long v) { return matchEquals("/options/num_predict", String.valueOf(v)); }
  public S stream(boolean v) { return matchEquals("/stream", String.valueOf(v)); }

  public S delayBetweenChunks(Duration v) {
    OllamaStub<S> next = copy();
    next.chunkDelay = v;
    return next.self();
  }

  /** Answers {@code stream: false} only; a request without the flag streams (Ollama default). */
  public RegisteredStub replyText(String text) {
    return replyBuffered("\"text\":" + json(text) + toolCallsField());
  }

  final RegisteredStub replyBuffered(String fieldsJson) {
    return send(kind, fieldsJson, "", 0, List.of("{\"path\":\"/stream\",\"equals\":false}"));
  }

  /** Answers {@code stream: true} or no flag. */
  public RegisteredStub replyStream(List<String> chunks) {
    return send(kind + ".stream",
        "\"chunks\":" + json(chunks) + toolCallsField() + chunkDelayField(chunkDelay), "", 0,
        List.of("{\"path\":\"/stream\",\"equalsOrMissing\":true}"));
  }

  /** Answers any request; priority 1 wins against an equally specific reply. */
  @Override
  public RegisteredStub replyError(int status, String body, String contentType) {
    return send("raw", rawFields(status, body, contentType, Map.of()), "", 1, List.of(ANY_POST));
  }
}
