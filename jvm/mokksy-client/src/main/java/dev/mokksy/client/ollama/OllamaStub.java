package dev.mokksy.client.ollama;

import dev.mokksy.client.MokksyServer;
import dev.mokksy.client.RegisteredStub;
import dev.mokksy.client.Stub;
import java.time.Duration;
import java.util.List;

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
  public S temperature(double v) { return matchEquals("/options/temperature", String.valueOf(v)); }
  public S seed(int v) { return matchEquals("/options/seed", String.valueOf(v)); }
  public S topP(double v) { return matchEquals("/options/top_p", String.valueOf(v)); }
  public S topK(int v) { return matchEquals("/options/top_k", String.valueOf(v)); }
  public S maxTokens(int v) { return matchEquals("/options/num_predict", String.valueOf(v)); }
  public S stream(boolean v) { return matchEquals("/stream", String.valueOf(v)); }

  public S delayBetweenChunks(Duration v) {
    this.chunkDelay = v;
    return self();
  }

  /** Extra members of the {@code respond} object, each starting with a comma. */
  String extraFields() {
    return "";
  }

  public RegisteredStub replyText(String text) {
    return send(kind, "\"text\":" + json(text) + extraFields());
  }

  public RegisteredStub replyStream(List<String> chunks) {
    return send(kind + ".stream",
        "\"chunks\":" + json(chunks) + extraFields() + ",\"chunkDelayMs\":" + chunkDelay.toMillis());
  }
}
