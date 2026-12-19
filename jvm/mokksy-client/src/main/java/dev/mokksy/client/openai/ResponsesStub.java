package dev.mokksy.client.openai;

import dev.mokksy.client.MokksyServer;
import dev.mokksy.client.RegisteredStub;
import dev.mokksy.client.Stub;

/**
 * OpenAI Responses API stubs ({@code POST /v1/responses}); input items are matched by substring.
 *
 * <pre>{@code
 * mokksy.openai().responses().model("gpt-4o").userMessageContains("hi").replyText("Hello");
 * }</pre>
 */
public final class ResponsesStub extends Stub<ResponsesStub> {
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
    // Specificity is compared before priority: an always-true condition offsets the `stream` condition of replyText.
    return send("raw", rawFields(status, body, contentType, java.util.Map.of()), "", 1,
        java.util.List.of("{\"path\":\"method\",\"equals\":\"POST\"}"));
  }

  public RegisteredStub replyText(String text) {
    return send("openai.responses", "\"text\":" + json(text), "", 0,
        java.util.List.of("{\"path\":\"/stream\",\"equalsOrMissing\":false}"));
  }
}
