package dev.mokksy.kotlin.client.anthropic

import dev.mokksy.kotlin.client.ChatStub
import dev.mokksy.kotlin.client.MokksyServer
import dev.mokksy.kotlin.client.Stub

/** Anthropic endpoints; obtain with [MokksyServer.anthropic]. */
public class Anthropic internal constructor(
    private val server: MokksyServer,
) {
    public fun messages(): AnthropicMessagesStub = AnthropicMessagesStub(server)
}

/** Anthropic `/v1/messages` stub. */
public class AnthropicMessagesStub internal constructor(
    server: MokksyServer,
) : ChatStub<AnthropicMessagesStub>(
        server,
        "/v1/messages",
        "anthropic.messages",
        "finishReason",
        "/system",
        "/max_tokens",
    ) {
    override fun newInstance(): Stub<AnthropicMessagesStub> = AnthropicMessagesStub(server)

    /** A tool result in the history contains `text`. */
    override fun toolResultContains(text: String): AnthropicMessagesStub =
        matchContains("/messages/*/content/[type=tool_result]/content", text)

    public fun topK(value: Long): AnthropicMessagesStub = matchValue("/top_k", value)

    /** Matches `metadata.user_id`. */
    public fun userId(value: String): AnthropicMessagesStub = matchValue("/metadata/user_id", value)
}
