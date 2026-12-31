package dev.mokksy.client.anthropic;

import dev.mokksy.client.ChatStub;
import dev.mokksy.client.MokksyClient;
import dev.mokksy.client.ProviderStub.ErrorOptions;

/** Anthropic {@code /v1/messages} stub. */
public final class AnthropicMessagesStub
    extends ChatStub<AnthropicMessagesStub, ChatStub.Reply, ChatStub.StreamReply, ErrorOptions> {
  AnthropicMessagesStub(MokksyClient server) {
    super(server, "/v1/messages", "anthropic.messages",
        new SamplingPaths("/temperature", "/top_p", "/max_tokens"),
        new MessagePaths("/messages/[role=user]/content", "/system",
            "/messages/*/content/[type=tool_result]/content"),
        false, REPLY, STREAM_REPLY, TYPED);
  }

  public AnthropicMessagesStub topK(long value) {
    return only("/top_k", value);
  }

  /** Matches {@code metadata.user_id}. */
  public AnthropicMessagesStub userId(String value) {
    return only("/metadata/user_id", value);
  }
}
