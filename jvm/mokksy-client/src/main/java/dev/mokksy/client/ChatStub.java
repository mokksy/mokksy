package dev.mokksy.client;

import java.time.Duration;
import java.util.Objects;
import java.util.function.Supplier;

/**
 * A chat endpoint; see {@link ChatApi}.
 *
 * <pre>{@code
 * mokksy.openai().chat().userMessageContains("weather")
 *     .reply(r -> r.toolCall("get_weather", Map.of("city", "Tallinn")));
 * // the next turn carries the tool result; this stub is more specific, so it wins
 * mokksy.openai().chat().userMessageContains("weather")
 *     .toolResultContains("sunny")
 *     .replyText("It is sunny");
 * }</pre>
 *
 * @param <S> the builder itself
 * @param <R> a whole reply
 * @param <T> the options of a streamed reply
 * @param <E> the options of {@code replyError}
 */
public abstract class ChatStub<S extends ChatStub<S, R, T, E>, R extends ToolCallReply<R>,
    T extends ToolCallReply<T>, E extends ProviderStub.RetryOptions<E>> extends GenerationStub<S, R, T, E> implements ChatApi<S, R, T, E> {
  /** The request fields of the message matchers. */
  protected record MessagePaths(String user, String system, String toolResult) {
    public MessagePaths {}
  }

  private final MessagePaths messages;

  protected ChatStub(MokksyClient server, String path, String kind, SamplingPaths paths, MessagePaths messages,
      boolean streamsByDefault, Supplier<R> replyType, Supplier<T> streamType, Supplier<E> errorOptions) {
    super(server, path, kind, paths, streamsByDefault, replyType, streamType, errorOptions);
    this.messages = messages;
  }

  @Override
  public S userMessageContains(String text) {
    return body(messages.user(), Match.contains(text));
  }

  @Override
  public S systemMessageContains(String text) {
    return body(messages.system(), Match.contains(text));
  }

  @Override
  public S toolResultContains(String text) {
    return body(messages.toolResult(), Match.contains(text));
  }

  /**
   * What OpenAI chat completions and Anthropic messages add to a reply.
   *
   * @param <O> the reply type itself
   */
  public abstract static class Fields<O extends Fields<O>> extends ToolCallReply<O> {
    private Fields() {}

    /** Sets the provider's finish reason; with tool calls the default is {@code tool_calls} or {@code tool_use}. */
    public O finishReason(String value) {
      return set("finishReason", Objects.requireNonNull(value));
    }

    /** Sets the response message identifier. */
    public O messageId(String value) {
      return set("messageId", Objects.requireNonNull(value));
    }
  }

  /** A whole chat reply. */
  public static final class Reply extends Fields<Reply> {
    /** For the provider builders. */
    private Reply() {}

    /** Sets the reply text, once. */
    public Reply text(String value) {
      if (has("text")) throw new IllegalStateException("The reply already has a text");
      return set("text", Objects.requireNonNull(value));
    }
  }

  /** Options of a streamed chat reply. */
  public static final class StreamReply extends Fields<StreamReply> {
    private StreamReply() {}

    /** Sets the delay between chunks. */
    public StreamReply chunkDelay(Duration value) {
      return millis("chunkDelayMs", value);
    }
  }

  /** The reply types, for the provider builders in other packages. */
  protected static final Supplier<Reply> REPLY = Reply::new;
  protected static final Supplier<StreamReply> STREAM_REPLY = StreamReply::new;
}
