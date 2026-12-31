package dev.mokksy.client;

import java.time.Duration;
import java.util.List;
import java.util.Map;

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
 *     .toolResultContains("sunny")
 *     .replyText("It is sunny");
 * }</pre>
 */
public abstract class ChatStub<S extends ChatStub<S>> extends Stub<S> implements ChatApi<S> {
  private final String kind;
  private final String finishKey;
  private final String systemPath;
  private final String maxTokensPath;
  private String finishReason;
  private String messageId;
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
  public S temperature(double v) { return matchNear("/temperature", v); }
  public S topP(double v) { return matchNear("/top_p", v); }
  @Override
  public S maxOutputTokens(long v) { return matchEquals(maxTokensPath, String.valueOf(v)); }
  public S userMessageContains(String text) { return matchContains("/messages/[role=user]/content", text); }
  public S systemMessageContains(String text) { return matchContains(systemPath, text); }

  /** Pins the id of the reply (Anthropic message id, OpenAI completion id). */
  public S messageId(String v) {
    ChatStub<S> next = copy();
    next.messageId = v;
    return next.self();
  }

  public S finishReason(String v) {
    ChatStub<S> next = copy();
    next.finishReason = v;
    return next.self();
  }
  public S delayBetweenChunks(Duration v) {
    ChatStub<S> next = copy();
    next.chunkDelay = v;
    return next.self();
  }

  /**
   * Adds a tool call to the reply; {@code argumentsJson} is a JSON object and {@code id} may be null. The finish reason becomes
   * {@code tool_calls} (OpenAI) or {@code tool_use} (Anthropic) unless {@link #finishReason} is set.
   */
  @Override
  public S toolCall(String name, String argumentsJson, String id) { return addToolCall(name, argumentsJson, id); }

  private static final String NOT_STREAMING = "{\"path\":\"/stream\",\"equalsOrMissing\":false}";
  private static final String STREAMING = "{\"path\":\"/stream\",\"equals\":true}";

  public RegisteredStub replyText(String text) {
    return send(kind, "\"text\":" + json(text) + finish(), "", 0, List.of(NOT_STREAMING));
  }

  /** Answers any request; priority 1 wins against an equally specific reply. */
  @Override
  public RegisteredStub replyError(int status, String body, String contentType) {
    return send("raw", rawFields(status, body, contentType, Map.of()), "", 1, List.of(ANY_POST));
  }

  @Override
  public RegisteredStub replyToolCalls() {
    requireToolCalls();
    return send(kind, finish().substring(1), "", 0, List.of(NOT_STREAMING));
  }

  public RegisteredStub replyStream(List<String> chunks) {
    return send(kind + ".stream", "\"chunks\":" + json(chunks) + finish() + chunkDelayField(chunkDelay), "", 0,
        List.of(STREAMING));
  }

  /** The optional members, each with a leading comma. */
  private String finish() {
    return toolCallsField()
        + (finishReason == null ? "" : ",\"" + finishKey + "\":" + json(finishReason))
        + (messageId == null ? "" : ",\"messageId\":" + json(messageId));
  }
}
