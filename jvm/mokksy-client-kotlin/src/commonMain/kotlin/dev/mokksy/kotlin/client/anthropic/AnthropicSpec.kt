package dev.mokksy.kotlin.client.anthropic

/** Legacy-style `anthropic.messages { } responds { }` request spec. */
public class AnthropicSpec internal constructor(internal val stub: AnthropicMessagesStub) {
    public var model: String? = null
    public var temperature: Double? = null
    public var maxOutputTokens: Long? = null
    public var topP: Double? = null
    public var topK: Long? = null
    public var userId: String? = null

    // applied once, after the block, so that the last assignment wins
    internal fun applyProperties() {
        model?.let(stub::model)
        temperature?.let(stub::temperature)
        maxOutputTokens?.let(stub::maxOutputTokens)
        topP?.let(stub::topP)
        topK?.let(stub::topK)
        userId?.let(stub::userId)
    }

    public fun systemMessageContains(text: String): AnthropicMessagesStub = stub.systemMessageContains(text)

    public fun userMessageContains(text: String): AnthropicMessagesStub = stub.userMessageContains(text)
}

public fun Anthropic.messages(block: AnthropicSpec.() -> Unit): AnthropicMessagesStub =
    messages().also { AnthropicSpec(it).apply(block).applyProperties() }
