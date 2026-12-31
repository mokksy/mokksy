package dev.mokksy.kotlin.client.anthropic

import dev.mokksy.kotlin.client.ChatReply
import dev.mokksy.kotlin.client.ChatSpec
import dev.mokksy.kotlin.client.ChatStreamReply
import dev.mokksy.kotlin.client.ChatStub
import dev.mokksy.kotlin.client.Definition
import dev.mokksy.kotlin.client.MessagePaths
import dev.mokksy.kotlin.client.Matched
import dev.mokksy.kotlin.client.MokksyClient
import dev.mokksy.kotlin.client.SamplingPaths
import dev.mokksy.kotlin.client.TypedErrorReply

private val SAMPLING = SamplingPaths("/temperature", "/top_p", "/max_tokens")
private val MESSAGES =
    MessagePaths(
        "/messages/[role=user]/content",
        "/system",
        "/messages/*/content/[type=tool_result]/content",
    )

/** Anthropic endpoints; obtain with [MokksyClient.anthropic]. */
public class Anthropic internal constructor(
    private val client: MokksyClient,
) {
    public fun messages(): AnthropicMessagesStub = AnthropicMessagesStub(client)

    public fun messages(block: AnthropicSpec.() -> Unit): AnthropicMessagesStub = messages()(block)
}

/** A messages request; unlike other chats it can match `top_k` and the user id. */
public class AnthropicSpec internal constructor(
    definition: Definition,
) : ChatSpec(definition, SAMPLING, MESSAGES) {
    public var topK: Long? by Matched("/top_k")

    /** Matches `metadata.user_id`. */
    public var userId: String? by Matched("/metadata/user_id")
}

/** Anthropic `/v1/messages` stub. */
public class AnthropicMessagesStub internal constructor(
    client: MokksyClient,
) : ChatStub<AnthropicMessagesStub, AnthropicSpec, ChatReply, ChatStreamReply, TypedErrorReply>(
        client,
        "/v1/messages",
        "anthropic.messages",
        false,
    ) {
    override fun newInstance(): AnthropicMessagesStub = AnthropicMessagesStub(client)

    override fun spec(definition: Definition): AnthropicSpec = AnthropicSpec(definition)

    override fun wholeReply(): ChatReply = ChatReply()

    override fun streamedReply(): ChatStreamReply = ChatStreamReply()

    override fun errorReply(): TypedErrorReply = TypedErrorReply()
}
