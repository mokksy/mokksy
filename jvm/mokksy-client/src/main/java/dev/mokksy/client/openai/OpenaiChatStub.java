package dev.mokksy.client.openai;

import dev.mokksy.client.ChatStub;
import dev.mokksy.client.MokksyServer;

/** OpenAI {@code /v1/chat/completions} stub. */
public final class OpenaiChatStub extends ChatStub<OpenaiChatStub> {
  OpenaiChatStub(MokksyServer server) {
    super(server, "/v1/chat/completions", "openai.chat", "finishReason", "/messages/[role=system]/content",
        "/max_completion_tokens");
  }

  /** A tool result in the history contains {@code text}. */
  public OpenaiChatStub toolResultContains(String text) { return matchContains("/messages/[role=tool]/content", text); }

  public OpenaiChatStub seed(int v) { return matchEquals("/seed", String.valueOf(v)); }
}
