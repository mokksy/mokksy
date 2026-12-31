package dev.mokksy.client.openai;

import dev.mokksy.client.ChatApi;
import dev.mokksy.client.MokksyServer;
import dev.mokksy.client.RegisteredStub;
import dev.mokksy.client.Stub;
import java.time.Duration;
import java.util.List;
import java.util.Map;

/**
 * OpenAI Responses API stubs ({@code POST /v1/responses}); input items are matched by substring.
 *
 * <pre>{@code
 * mokksy.openai().responses().model("gpt-6-luna").userMessageContains("hi").replyText("Hello");
 * }</pre>
 */
public final class ResponsesStub extends Stub<ResponsesStub> implements ChatApi<ResponsesStub> {
  private static final String NOT_STREAMING = "{\"path\":\"/stream\",\"equalsOrMissing\":false}";
  private static final String STREAMING = "{\"path\":\"/stream\",\"equals\":true}";

  private Duration chunkDelay = Duration.ZERO;

  ResponsesStub(MokksyServer server) {
    super(server, "/v1/responses");
  }

  public ResponsesStub model(String v) { return matchEquals("/model", json(v)); }
  public ResponsesStub temperature(double v) { return matchNear("/temperature", v); }
  public ResponsesStub topP(double v) { return matchNear("/top_p", v); }
  @Override
  public ResponsesStub maxOutputTokens(long v) { return matchEquals("/max_output_tokens", String.valueOf(v)); }
  public ResponsesStub instructionsContains(String text) { return matchContains("/instructions", text); }
  /** Same as {@link #instructionsContains}. */
  @Override
  public ResponsesStub systemMessageContains(String text) { return instructionsContains(text); }
  @Override
  public ResponsesStub userMessageContains(String text) { return inputContains(text); }

  /** Any string inside {@code input} (text, image URL, file id or file name) must contain {@code text}. */
  public ResponsesStub inputContains(String text) { return matchContains("/input", text); }

  /** A tool result in the history contains {@code text}. */
  public ResponsesStub toolResultContains(String text) { return matchContains("/input/[type=function_call_output]/output", text); }

  /** Priority 1 wins against an equally specific reply. */
  @Override
  public RegisteredStub replyError(int status, String body, String contentType) {
    return send("raw", rawFields(status, body, contentType, Map.of()), "", 1,
        List.of(ANY_POST));
  }

  public ResponsesStub delayBetweenChunks(Duration v) {
    var next = copy();
    next.chunkDelay = v;
    return next;
  }

  /**
   * Adds a {@code function_call} output item to the reply; {@code argumentsJson} is a JSON object and
   * {@code id}, which may be null, becomes the {@code call_id}.
   *
   * <pre>{@code
   * mokksy.openai().responses().userMessageContains("weather")
   *     .toolCall("get_weather", "{\"city\":\"Tallinn\"}")
   *     .replyToolCalls();
   * }</pre>
   */
  @Override
  public ResponsesStub toolCall(String name, String argumentsJson, String id) {
    return addToolCall(name, argumentsJson, id);
  }

  /** Answers requests with {@code stream} false or omitted. */
  public RegisteredStub replyText(String text) {
    return send("openai.responses", "\"text\":" + json(text) + toolCallsField(), "", 0, List.of(NOT_STREAMING));
  }

  @Override
  public RegisteredStub replyToolCalls() {
    requireToolCalls();
    return send("openai.responses", toolCallsField().substring(1), "", 0, List.of(NOT_STREAMING));
  }

  /** Server-sent events, one {@code response.output_text.delta} per chunk; answers only {@code stream: true}. */
  public RegisteredStub replyStream(List<String> chunks) {
    return send("openai.responses.stream",
        "\"chunks\":" + json(chunks) + toolCallsField() + chunkDelayField(chunkDelay), "", 0, List.of(STREAMING));
  }
}
