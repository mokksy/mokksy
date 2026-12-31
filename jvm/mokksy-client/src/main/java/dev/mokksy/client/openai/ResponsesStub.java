package dev.mokksy.client.openai;

import dev.mokksy.client.ChatStub;
import dev.mokksy.client.MokksyClient;
import dev.mokksy.client.ProviderStub.ErrorOptions;
import dev.mokksy.client.ToolCallReply;
import java.time.Duration;
import java.util.Objects;

/**
 * OpenAI Responses API stubs ({@code POST /v1/responses}); input items are matched by substring.
 *
 * <pre>{@code
 * mokksy.openai().responses().model("gpt-6-luna").userMessageContains("hi").replyText("Hello");
 * }</pre>
 */
public final class ResponsesStub
    extends ChatStub<ResponsesStub, ResponsesStub.Reply, ResponsesStub.StreamReply, ErrorOptions> {
  ResponsesStub(MokksyClient server) {
    super(server, "/v1/responses", "openai.responses",
        new SamplingPaths("/temperature", "/top_p", "/max_output_tokens"),
        new MessagePaths("/input", "/instructions", "/input/[type=function_call_output]/output"),
        false, Reply::new, StreamReply::new, TYPED);
  }

  /** Same as {@link #systemMessageContains}. */
  public ResponsesStub instructionsContains(String text) {
    return systemMessageContains(text);
  }

  /** Any string inside {@code input} (text, image URL, file id or file name); same as {@link #userMessageContains}. */
  public ResponsesStub inputContains(String text) {
    return userMessageContains(text);
  }

  /** A whole Responses reply; a tool call becomes a {@code function_call} output item. */
  public static final class Reply extends ToolCallReply<Reply> {
    private Reply() {}

    /** Sets the output text, once. */
    public Reply text(String value) {
      if (has("text")) throw new IllegalStateException("The reply already has a text");
      return set("text", Objects.requireNonNull(value));
    }
  }

  /** Options of a streamed Responses reply. */
  public static final class StreamReply extends ToolCallReply<StreamReply> {
    private StreamReply() {}

    /** Sets the delay between chunks. */
    public StreamReply chunkDelay(Duration value) {
      return millis("chunkDelayMs", value);
    }
  }
}
