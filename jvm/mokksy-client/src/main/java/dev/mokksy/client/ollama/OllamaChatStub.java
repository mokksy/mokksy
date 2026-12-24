package dev.mokksy.client.ollama;

import dev.mokksy.client.ChatApi;
import dev.mokksy.client.MokksyServer;
import dev.mokksy.client.RegisteredStub;

/** Ollama {@code /api/chat} stub. */
public final class OllamaChatStub extends OllamaStub<OllamaChatStub> implements ChatApi<OllamaChatStub> {
  OllamaChatStub(MokksyServer server) {
    super(server, "/api/chat", "ollama.chat");
  }

  public OllamaChatStub userMessageContains(String text) { return matchContains("/messages/[role=user]/content", text); }
  public OllamaChatStub systemMessageContains(String text) { return matchContains("/messages/[role=system]/content", text); }

  /** The history holds a result of the tool {@code name}, sent as {@code tool_name}; LangChain4j does not send it. */
  public OllamaChatStub toolResult(String name) { return matchEquals("/messages/[role=tool]/tool_name", json(name)); }
  /** A tool result in the history contains {@code text}. */
  public OllamaChatStub toolResultContains(String text) { return matchContains("/messages/[role=tool]/content", text); }

  @Override
  public OllamaChatStub toolCall(String name, String argumentsJson, String id) { return addToolCall(name, argumentsJson, id); }

  /** Answers {@code stream: false} only; for a stream, use {@code replyStream(List.of())}. */
  @Override
  public RegisteredStub replyToolCalls() {
    requireToolCalls();
    return replyBuffered(toolCallsField());
  }
}
