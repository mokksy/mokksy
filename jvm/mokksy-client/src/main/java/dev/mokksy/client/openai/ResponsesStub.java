package dev.mokksy.client.openai;

import dev.mokksy.client.MokksyServer;
import dev.mokksy.client.RegisteredStub;
import dev.mokksy.client.Stub;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

/**
 * OpenAI Responses API stubs ({@code POST /v1/responses}); input items are matched by substring.
 *
 * <pre>{@code
 * mokksy.openai().responses().model("gpt-6-luna").userMessageContains("hi").replyText("Hello");
 * }</pre>
 */
public final class ResponsesStub extends Stub<ResponsesStub> {
  private static final String NOT_STREAMING = "{\"path\":\"/stream\",\"equalsOrMissing\":false}";
  private static final String STREAMING = "{\"path\":\"/stream\",\"equals\":true}";

  private final List<String> toolCalls = new ArrayList<>();
  private Duration chunkDelay = Duration.ZERO;

  ResponsesStub(MokksyServer server) {
    super(server, "/v1/responses");
  }

  public ResponsesStub model(String v) { return matchEquals("/model", json(v)); }
  public ResponsesStub temperature(double v) { return matchEquals("/temperature", String.valueOf(v)); }
  public ResponsesStub maxOutputTokens(long v) { return matchEquals("/max_output_tokens", String.valueOf(v)); }
  public ResponsesStub instructionsContains(String text) { return matchContains("/instructions", text); }
  public ResponsesStub userMessageContains(String text) { return inputContains(text); }

  /** Any string inside {@code input} (text, image URL, file id or file name) must contain {@code text}. */
  public ResponsesStub inputContains(String text) { return matchContains("/input", text); }

  /** A tool result in the history contains {@code text}. */
  public ResponsesStub toolResultContains(String text) { return matchContains("/input/[type=function_call_output]/output", text); }

  /** Priority 1 wins against an equally specific reply. */
  @Override
  public RegisteredStub replyError(int status, String body, String contentType) {
    return send("raw", rawFields(status, body, contentType, java.util.Map.of()), "", 1,
        java.util.List.of(ANY_POST));
  }

  public ResponsesStub delayBetweenChunks(Duration v) { this.chunkDelay = v; return this; }

  /**
   * Adds a {@code function_call} output item to the reply; {@code argumentsJson} is a JSON object.
   *
   * <pre>{@code
   * mokksy.openai().responses().userMessageContains("weather")
   *     .toolCall("get_weather", "{\"city\":\"Tallinn\"}")
   *     .replyToolCalls();
   * }</pre>
   */
  public ResponsesStub toolCall(String name, String argumentsJson) {
    toolCalls.add("{\"name\":" + json(name) + ",\"arguments\":" + argumentsJson + "}");
    return this;
  }

  /** Answers requests with {@code stream} false or omitted. */
  public RegisteredStub replyText(String text) {
    return send("openai.responses", "\"text\":" + json(text) + toolCallsField(), "", 0, List.of(NOT_STREAMING));
  }

  /** Replies with the tool calls added by {@link #toolCall} and no text. For a stream, use {@code replyStream(List.of())}. */
  public RegisteredStub replyToolCalls() {
    if (toolCalls.isEmpty()) throw new IllegalStateException("call toolCall(...) before replyToolCalls()");
    return send("openai.responses", toolCallsField().substring(1), "", 0, List.of(NOT_STREAMING));
  }

  /** Server-sent events, one {@code response.output_text.delta} per chunk; answers only {@code stream: true}. */
  public RegisteredStub replyStream(List<String> chunks) {
    return send("openai.responses.stream",
        "\"chunks\":" + json(chunks) + toolCallsField() + chunkDelayField(chunkDelay), "", 0, List.of(STREAMING));
  }

  /** The {@code toolCalls} member with a leading comma, or nothing. */
  private String toolCallsField() {
    return toolCalls.isEmpty() ? "" : ",\"toolCalls\":[" + String.join(",", toolCalls) + "]";
  }
}
