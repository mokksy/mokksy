package dev.mokksy.client.anthropic;

import dev.mokksy.client.ChatStub;
import dev.mokksy.client.MokksyServer;

/** Anthropic {@code /v1/messages} stub. */
public final class AnthropicMessagesStub extends ChatStub<AnthropicMessagesStub> {
  AnthropicMessagesStub(MokksyServer server) {
    super(server, "/v1/messages", "anthropic.messages", "finishReason", "/system", "/max_tokens");
  }

  /** A tool result in the history contains {@code text}. */
  public AnthropicMessagesStub toolResultContains(String text) { return matchContains("/messages/*/content/[type=tool_result]/content", text); }

  public AnthropicMessagesStub topK(long v) { return matchEquals("/top_k", String.valueOf(v)); }

  /** Matches {@code metadata.user_id}. */
  public AnthropicMessagesStub userId(String v) { return matchEquals("/metadata/user_id", json(v)); }
}
