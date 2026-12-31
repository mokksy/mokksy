package dev.mokksy.kotlin.client.anthropic

/** Legacy-style `anthropic.messages { } responds { }` request spec. */
public class AnthropicSpec internal constructor(internal var stub: AnthropicMessagesStub) {
    public var model: String? = null
    public var temperature: Double? = null
    public var maxOutputTokens: Long? = null
    public var topP: Double? = null
    public var topK: Long? = null
    public var userId: String? = null

    // applied once, after the block, so that the last assignment wins
    internal fun applyProperties(): AnthropicMessagesStub {
        model?.let { update { model(it) } }
        temperature?.let { update { temperature(it) } }
        maxOutputTokens?.let { update { maxOutputTokens(it) } }
        topP?.let { update { topP(it) } }
        topK?.let { update { topK(it) } }
        userId?.let { update { userId(it) } }
        return stub
    }

    private fun update(change: AnthropicMessagesStub.() -> AnthropicMessagesStub): AnthropicMessagesStub =
        stub.change().also { stub = it }

    public fun systemMessageContains(text: String): AnthropicMessagesStub = update { systemMessageContains(text) }

    public fun userMessageContains(text: String): AnthropicMessagesStub = update { userMessageContains(text) }
}

public fun Anthropic.messages(block: AnthropicSpec.() -> Unit): AnthropicMessagesStub =
    AnthropicSpec(messages()).apply(block).applyProperties()
