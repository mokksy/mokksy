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

  /** The history holds a result of the tool {@code name}, sent as {@code tool_name}; LangChain4j does not send it. */
  public OllamaChatStub toolResult(String name) { return matchEquals("/messages/[role=tool]/tool_name", json(name)); }
  /** A tool result in the history contains {@code text}. */
  public OllamaChatStub toolResultContains(String text) { return matchContains("/messages/[role=tool]/content", text); }

  /**
   * Native tool calls to attach to the assistant message: a JSON array of {@code {name, arguments?, id?}} objects
   * ({@code arguments} is an object; {@code id} is optional and sent when set).
   */
  public OllamaChatStub toolCalls(String json) {
    this.toolCallsJson = json;
    return this;
  }

  @Override
  String extraFields() {
    return toolCallsJson == null ? "" : ",\"toolCalls\":" + toolCallsJson;
  }
}
