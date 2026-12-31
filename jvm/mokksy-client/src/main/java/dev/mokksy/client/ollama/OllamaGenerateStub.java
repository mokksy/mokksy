package dev.mokksy.client.ollama;

import com.google.gson.JsonObject;
import dev.mokksy.client.GenerationStub;
import dev.mokksy.client.Match;
import dev.mokksy.client.MokksyClient;
import dev.mokksy.client.ProviderStub.OllamaError;
import dev.mokksy.client.ReplyFields;
import java.time.Duration;
import java.util.Objects;

/** Ollama {@code /api/generate} stub; streams as {@link OllamaChatStub} does. */
public final class OllamaGenerateStub
    extends GenerationStub<OllamaGenerateStub, OllamaGenerateStub.Reply, OllamaGenerateStub.StreamReply, OllamaError>
    implements OllamaSampling<OllamaGenerateStub> {
  OllamaGenerateStub(MokksyClient server) {
    super(server, "/api/generate", "ollama.generate",
        new SamplingPaths("/options/temperature", "/options/top_p", "/options/num_predict"),
        true, Reply::new, StreamReply::new, UNTYPED);
  }

  @Override
  protected void validate(boolean stream, JsonObject fields) {
    if (!stream && !fields.has("text")) throw new IllegalArgumentException("Reply needs text");
  }

  @Override
  public OllamaGenerateStub seed(long value) {
    return only("/options/seed", value);
  }

  @Override
  public OllamaGenerateStub topK(long value) {
    return only("/options/top_k", value);
  }

  public OllamaGenerateStub promptContains(String text) {
    return body("/prompt", Match.contains(text));
  }

  public OllamaGenerateStub systemContains(String text) {
    return body("/system", Match.contains(text));
  }

  /** A whole Ollama generate reply. */
  public static final class Reply extends ReplyFields<Reply> {
    private Reply() {}

    /** Sets the reply text, once. */
    public Reply text(String value) {
      if (has("text")) throw new IllegalStateException("The reply already has a text");
      return set("text", Objects.requireNonNull(value));
    }

    /** Sets {@code done_reason}. */
    public Reply finishReason(String value) {
      return set("finishReason", Objects.requireNonNull(value));
    }
  }

  /** Options of a streamed Ollama generate reply. */
  public static final class StreamReply extends ReplyFields<StreamReply> {
    private StreamReply() {}

    /** Sets {@code done_reason}. */
    public StreamReply finishReason(String value) {
      return set("finishReason", Objects.requireNonNull(value));
    }

    /** Sets the delay between chunks. */
    public StreamReply chunkDelay(Duration value) {
      return millis("chunkDelayMs", value);
    }
  }
}
