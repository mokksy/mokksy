@file:Suppress("TooManyFunctions")

package dev.mokksy.kotlin.client.ollama

import dev.mokksy.kotlin.client.ChatSpec
import dev.mokksy.kotlin.client.ChatStub
import dev.mokksy.kotlin.client.Definition
import dev.mokksy.kotlin.client.EmbedStub
import dev.mokksy.kotlin.client.ErrorReply
import dev.mokksy.kotlin.client.GenerationSpec
import dev.mokksy.kotlin.client.GenerationStub
import dev.mokksy.kotlin.client.InputSpec
import dev.mokksy.kotlin.client.Match
import dev.mokksy.kotlin.client.Matched
import dev.mokksy.kotlin.client.MessagePaths
import dev.mokksy.kotlin.client.MokksyClient
import dev.mokksy.kotlin.client.OllamaChatReply
import dev.mokksy.kotlin.client.OllamaChatStreamReply
import dev.mokksy.kotlin.client.OllamaGenerateReply
import dev.mokksy.kotlin.client.OllamaGenerateStreamReply
import dev.mokksy.kotlin.client.SamplingPaths

private val SAMPLING = SamplingPaths("/options/temperature", "/options/top_p", "/options/num_predict")
private val MESSAGES =
    MessagePaths(
        "/messages/[role=user]/content",
        "/messages/[role=system]/content",
        "/messages/[role=tool]/content",
    )

/** Ollama endpoints; obtain with [MokksyClient.ollama]. */
public class Ollama internal constructor(
    private val client: MokksyClient,
) {
    public fun chat(): OllamaChatStub = OllamaChatStub(client)

    public fun chat(block: OllamaChatSpec.() -> Unit): OllamaChatStub = chat()(block)

    public fun generate(): OllamaGenerateStub = OllamaGenerateStub(client)

    public fun generate(block: OllamaGenerateSpec.() -> Unit): OllamaGenerateStub = generate()(block)

    public fun embed(): OllamaEmbedStub = OllamaEmbedStub(client)

    public fun embed(block: InputSpec.() -> Unit): OllamaEmbedStub = embed()(block)
}

/** An `/api/chat` request. */
public class OllamaChatSpec internal constructor(
    definition: Definition,
) : ChatSpec(definition, SAMPLING, MESSAGES) {
    public var topK: Long? by Matched("/options/top_k")

    public var seed: Long? by Matched("/options/seed")

    /** The history holds a result of the tool [name], sent as `tool_name`; LangChain4j does not send it. */
    public fun toolResult(name: String): Unit = body("/messages/[role=tool]/tool_name", name)
}

/** An `/api/generate` request. */
public class OllamaGenerateSpec internal constructor(
    definition: Definition,
) : GenerationSpec(definition, SAMPLING) {
    public var topK: Long? by Matched("/options/top_k")

    public var seed: Long? by Matched("/options/seed")

    public fun promptContains(text: String): Unit = body("/prompt", Match.contains(text))

    public fun systemContains(text: String): Unit = body("/system", Match.contains(text))
}

/**
 * Ollama `/api/chat` stub: a whole reply answers `stream: false`; `replyStream` answers `stream: true` or no flag and
 * sends NDJSON.
 */
public class OllamaChatStub internal constructor(
    client: MokksyClient,
) : ChatStub<OllamaChatStub, OllamaChatSpec, OllamaChatReply, OllamaChatStreamReply, ErrorReply>(
        client,
        "/api/chat",
        "ollama.chat",
        true,
    ) {
    override fun newInstance(): OllamaChatStub = OllamaChatStub(client)

    override fun spec(definition: Definition): OllamaChatSpec = OllamaChatSpec(definition)

    override fun wholeReply(): OllamaChatReply = OllamaChatReply()

    override fun streamedReply(): OllamaChatStreamReply = OllamaChatStreamReply()

    override fun errorReply(): ErrorReply = ErrorReply()
}

/** Ollama `/api/generate` stub; streams as [OllamaChatStub] does. */
public class OllamaGenerateStub internal constructor(
    client: MokksyClient,
) : GenerationStub<
        OllamaGenerateStub,
        OllamaGenerateSpec,
        OllamaGenerateReply,
        OllamaGenerateStreamReply,
        ErrorReply,
    >(client, "/api/generate", "ollama.generate", true) {
    override fun newInstance(): OllamaGenerateStub = OllamaGenerateStub(client)

    override fun spec(definition: Definition): OllamaGenerateSpec = OllamaGenerateSpec(definition)

    override fun wholeReply(): OllamaGenerateReply = OllamaGenerateReply()

    override fun streamedReply(): OllamaGenerateStreamReply = OllamaGenerateStreamReply()

    override fun errorReply(): ErrorReply = ErrorReply()
}

/** Ollama `/api/embed` stub. */
public class OllamaEmbedStub internal constructor(
    client: MokksyClient,
) : EmbedStub<OllamaEmbedStub, ErrorReply>(client, "/api/embed", "ollama", "ollama.embed") {
    override fun newInstance(): OllamaEmbedStub = OllamaEmbedStub(client)

    override fun errorReply(): ErrorReply = ErrorReply()
}
