package dev.mokksy.client.openai;

import dev.mokksy.client.ChatStub;
import dev.mokksy.client.MokksyClient;
import dev.mokksy.client.ProviderStub.ErrorOptions;

/** OpenAI {@code /v1/chat/completions} stub. */
public final class OpenaiChatStub
    extends ChatStub<OpenaiChatStub, ChatStub.Reply, ChatStub.StreamReply, ErrorOptions> {
  OpenaiChatStub(MokksyClient server) {
    super(server, "/v1/chat/completions", "openai.chat",
        new SamplingPaths("/temperature", "/top_p", "/max_completion_tokens"),
        new MessagePaths("/messages/[role=user]/content", "/messages/[role=system]/content",
            "/messages/[role=tool]/content"),
        false, REPLY, STREAM_REPLY, TYPED);
  }

  public OpenaiChatStub seed(long value) {
    return body("/seed", value);
  }
}
