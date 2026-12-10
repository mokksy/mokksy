package dev.mokksy.client.ollama;

import dev.mokksy.client.MokksyServer;

/** Ollama {@code /api/chat} stub. */
public final class OllamaChatStub extends OllamaStub<OllamaChatStub> {
  private String toolCallsJson;

  OllamaChatStub(MokksyServer server) {
    super(server, "/api/chat", "ollama.chat");
  }

  public OllamaChatStub userMessageContains(String text) { return matchContains("/messages/[role=user]/content", text); }
  public OllamaChatStub systemMessageContains(String text) { return matchContains("/messages/[role=system]/content", text); }

  /** Raw JSON array of {@code tool_calls} to attach to the assistant message. */
  public OllamaChatStub toolCalls(String json) {
    this.toolCallsJson = json;
    return this;
  }

  @Override
  String extraFields() {
    return toolCallsJson == null ? "" : ",\"toolCalls\":" + toolCallsJson;
  }
}
