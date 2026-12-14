package dev.mokksy.client;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

/**
 * Shared builder of the OpenAI chat-completions and Anthropic messages stubs; see
 * {@link dev.mokksy.client.openai.OpenaiChatStub} and {@link dev.mokksy.client.anthropic.AnthropicMessagesStub}.
 *
 * <pre>{@code
 * mokksy.openai().chat().userMessageContains("weather")
 *     .toolCall("get_weather", "{\"city\":\"Tallinn\"}")
 *     .replyToolCalls();
 * // the next turn carries the tool result; this stub is more specific, so it wins
 * mokksy.openai().chat().userMessageContains("weather")
 *     .matchContains("/messages/[role=tool]/content", "sunny")
 *     .replyText("It is sunny");
 * }</pre>
 */
public abstract class ChatStub<S extends ChatStub<S>> extends Stub<S> {
  private final String kind;
  private final String finishKey;
  private final String systemPath;
  private final String maxTokensPath;
  private String finishReason;
  private String messageId;
  private final List<String> toolCalls = new ArrayList<>();
  private Duration chunkDelay = Duration.ZERO;

  protected ChatStub(MokksyServer server, String path, String kind, String finishKey, String systemPath,
      String maxTokensPath) {
    super(server, path);
    this.kind = kind;
    this.finishKey = finishKey;
    this.systemPath = systemPath;
    this.maxTokensPath = maxTokensPath;
  }

  public S model(String v) { return matchEquals("/model", json(v)); }
  public S temperature(double v) { return matchEquals("/temperature", String.valueOf(v)); }
  public S topP(double v) { return matchEquals("/top_p", String.valueOf(v)); }
  public S maxTokens(long v) { return matchEquals(maxTokensPath, String.valueOf(v)); }
  public S userMessageContains(String text) { return matchContains("/messages/[role=user]/content", text); }
  public S systemMessageContains(String text) { return matchContains(systemPath, text); }

  /** Pins the id of the reply (Anthropic message id, OpenAI completion id). */
  public S messageId(String v) { this.messageId = v; return self(); }

  public S finishReason(String v) { this.finishReason = v; return self(); }
  public S delayBetweenChunks(Duration v) { this.chunkDelay = v; return self(); }

  /**
   * Adds a tool call to the reply; {@code argumentsJson} is a JSON object. The finish reason becomes
   * {@code tool_calls} (OpenAI) or {@code tool_use} (Anthropic) unless {@link #finishReason} is set.
   */
  public S toolCall(String name, String argumentsJson) {
    toolCalls.add("{\"name\":" + json(name) + ",\"arguments\":" + argumentsJson + "}");
    return self();
  }

  private static final String NOT_STREAMING = "{\"path\":\"/stream\",\"equalsOrMissing\":false}";
  private static final String STREAMING = "{\"path\":\"/stream\",\"equals\":true}";
  // Specificity is compared before priority: an always-true condition offsets the `stream` condition of the replies.
  private static final String ANY_POST = "{\"path\":\"method\",\"equals\":\"POST\"}";

  public RegisteredStub replyText(String text) {
    return send(kind, "\"text\":" + json(text) + finish(), "", 0, List.of(NOT_STREAMING));
  }

  /** Answers any request; priority 1 wins against an equally specific reply. */
  @Override
  public RegisteredStub replyError(int status, String body, String contentType) {
    return send("raw", rawFields(status, body, contentType, java.util.Map.of()), "", 1, List.of(ANY_POST));
  }

  /** Replies with the tool calls added by {@link #toolCall} and no text. For a stream, use {@code replyStream(List.of())}. */
  public RegisteredStub replyToolCalls() {
    if (toolCalls.isEmpty()) throw new IllegalStateException("call toolCall(...) before replyToolCalls()");
    return send(kind, finish().substring(1), "", 0, List.of(NOT_STREAMING));
  }

  public RegisteredStub replyStream(List<String> chunks) {
    return send(kind + ".stream", "\"chunks\":" + json(chunks) + finish() + chunkDelayField(chunkDelay), "", 0,
        List.of(STREAMING));
  }

  /** The optional members, each with a leading comma. */
  private String finish() {
    return (toolCalls.isEmpty() ? "" : ",\"toolCalls\":[" + String.join(",", toolCalls) + "]")
        + (finishReason == null ? "" : ",\"" + finishKey + "\":" + json(finishReason))
        + (messageId == null ? "" : ",\"messageId\":" + json(messageId));
  }
}
