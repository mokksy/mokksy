package dev.mokksy.client.ollama;

import dev.mokksy.client.ChatStub;
import dev.mokksy.client.MokksyClient;
import dev.mokksy.client.ProviderStub.OllamaError;
import dev.mokksy.client.ToolCallReply;
import java.time.Duration;
import java.util.Objects;

/**
 * Ollama {@code /api/chat} stub. A request without a {@code stream} flag asks for a stream (NDJSON), as in Ollama.
 */
public final class OllamaChatStub
    extends ChatStub<OllamaChatStub, OllamaChatStub.Reply, OllamaChatStub.StreamReply, OllamaError>
    implements OllamaSampling<OllamaChatStub> {
  OllamaChatStub(MokksyClient server) {
    super(server, "/api/chat", "ollama.chat",
        new SamplingPaths("/options/temperature", "/options/top_p", "/options/num_predict"),
        new MessagePaths("/messages/[role=user]/content", "/messages/[role=system]/content",
            "/messages/[role=tool]/content"),
        true, Reply::new, StreamReply::new, UNTYPED);
  }

  @Override
  public OllamaChatStub seed(long value) {
    return only("/options/seed", value);
  }

  @Override
  public OllamaChatStub topK(long value) {
    return only("/options/top_k", value);
  }

  /** The history holds a result of the tool {@code name}, sent as {@code tool_name}; LangChain4j does not send it. */
  public OllamaChatStub toolResult(String name) {
    return body("/messages/[role=tool]/tool_name", name);
  }

  /** A whole Ollama chat reply. */
  public static final class Reply extends ToolCallReply<Reply> {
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

  /** Options of a streamed Ollama chat reply. */
  public static final class StreamReply extends ToolCallReply<StreamReply> {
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
