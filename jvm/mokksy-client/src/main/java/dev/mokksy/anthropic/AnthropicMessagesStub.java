package dev.mokksy.anthropic;

import dev.mokksy.ChatStub;
import dev.mokksy.MokksyServer;

/** Anthropic {@code /v1/messages} stub. */
public final class AnthropicMessagesStub extends ChatStub<AnthropicMessagesStub> {
  AnthropicMessagesStub(MokksyServer server) {
    super(server, "/v1/messages", "anthropic.messages", "finishReason", "/system", "/max_tokens");
  }

  public AnthropicMessagesStub topK(long v) { return matchEquals("/top_k", String.valueOf(v)); }

  /** Matches {@code metadata.user_id}. */
  public AnthropicMessagesStub userId(String v) { return matchEquals("/metadata/user_id", json(v)); }
}
