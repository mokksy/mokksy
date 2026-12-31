@file:Suppress("TooManyFunctions")

package dev.mokksy.kotlin.client.openai

import dev.mokksy.kotlin.client.ChatSpec
import dev.mokksy.kotlin.client.ChatStreamReply
import dev.mokksy.kotlin.client.ChatReply
import dev.mokksy.kotlin.client.ChatStub
import dev.mokksy.kotlin.client.Definition
import dev.mokksy.kotlin.client.EmbedStub
import dev.mokksy.kotlin.client.InputSpec
import dev.mokksy.kotlin.client.Match
import dev.mokksy.kotlin.client.Matched
import dev.mokksy.kotlin.client.MessagePaths
import dev.mokksy.kotlin.client.MokksyClient
import dev.mokksy.kotlin.client.ModerationReply
import dev.mokksy.kotlin.client.ProviderStub
import dev.mokksy.kotlin.client.RegisteredStub
import dev.mokksy.kotlin.client.SamplingPaths
import dev.mokksy.kotlin.client.StreamReply
import dev.mokksy.kotlin.client.TextReply
import dev.mokksy.kotlin.client.TypedErrorReply
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.put

private val SAMPLING = SamplingPaths("/temperature", "/top_p", "/max_completion_tokens")
private val MESSAGES =
    MessagePaths(
        "/messages/[role=user]/content",
        "/messages/[role=system]/content",
        "/messages/[role=tool]/content",
    )
private val RESPONSES_SAMPLING = SamplingPaths("/temperature", "/top_p", "/max_output_tokens")
private val RESPONSES_MESSAGES =
    MessagePaths("/input", "/instructions", "/input/[type=function_call_output]/output")

/** OpenAI endpoints; obtain with [MokksyClient.openai]. */
public class OpenAi internal constructor(
    private val client: MokksyClient,
) {
    public fun chat(): OpenaiChatStub = OpenaiChatStub(client)

    public fun chat(block: OpenaiChatSpec.() -> Unit): OpenaiChatStub = chat()(block)

    public fun responses(): ResponsesStub = ResponsesStub(client)

    public fun responses(block: ResponsesSpec.() -> Unit): ResponsesStub = responses()(block)

    public fun embeddings(): EmbeddingsStub = EmbeddingsStub(client)

    public fun embeddings(block: InputSpec.() -> Unit): EmbeddingsStub = embeddings()(block)

    public fun moderations(): ModerationStub = ModerationStub(client)

    public fun moderations(block: InputSpec.() -> Unit): ModerationStub = moderations()(block)
}

/** A chat-completions request; unlike other chats it can match `seed`. */
public class OpenaiChatSpec internal constructor(
    definition: Definition,
) : ChatSpec(definition, SAMPLING, MESSAGES) {
    public var seed: Long? by Matched("/seed")
}

/**
 * OpenAI `/v1/chat/completions` stub.
 *
 * ```kotlin
 * mokksy.openai.chat { userMessageContains("weather") } reply { toolCall("get_weather") }
 * // the next turn carries the tool result; this stub is more specific, so it wins
 * mokksy.openai.chat {
 *     userMessageContains("weather")
 *     toolResultContains("sunny")
 * } replyText "It is sunny"
 * ```
 */
public class OpenaiChatStub internal constructor(
    client: MokksyClient,
) : ChatStub<OpenaiChatStub, OpenaiChatSpec, ChatReply, ChatStreamReply, TypedErrorReply>(
        client,
        "/v1/chat/completions",
        "openai.chat",
        false,
    ) {
    override fun newInstance(): OpenaiChatStub = OpenaiChatStub(client)

    override fun spec(definition: Definition): OpenaiChatSpec = OpenaiChatSpec(definition)

    override fun wholeReply(): ChatReply = ChatReply()

    override fun streamedReply(): ChatStreamReply = ChatStreamReply()

    override fun errorReply(): TypedErrorReply = TypedErrorReply()
}

/** A Responses API request; input items are matched by substring. */
public class ResponsesSpec internal constructor(
    definition: Definition,
) : ChatSpec(definition, RESPONSES_SAMPLING, RESPONSES_MESSAGES) {
    public fun instructionsContains(text: String): Unit = systemMessageContains(text)

    /** Any string inside `input` (text, image URL, file id or file name) must contain [text]. */
    public fun inputContains(text: String): Unit = body("/input", Match.contains(text))
}

/** OpenAI Responses API stubs (`POST /v1/responses`). */
public class ResponsesStub internal constructor(
    client: MokksyClient,
) : ChatStub<ResponsesStub, ResponsesSpec, TextReply, StreamReply, TypedErrorReply>(
        client,
        "/v1/responses",
        "openai.responses",
        false,
    ) {
    override fun newInstance(): ResponsesStub = ResponsesStub(client)

    override fun spec(definition: Definition): ResponsesSpec = ResponsesSpec(definition)

    override fun wholeReply(): TextReply = TextReply()

    override fun streamedReply(): StreamReply = StreamReply()

    override fun errorReply(): TypedErrorReply = TypedErrorReply()
}

/** OpenAI `/v1/embeddings` stubs. */
public class EmbeddingsStub internal constructor(
    client: MokksyClient,
) : EmbedStub<EmbeddingsStub, TypedErrorReply>(client, "/v1/embeddings", "openai", "openai.embeddings") {
    override fun newInstance(): EmbeddingsStub = EmbeddingsStub(client)

    override fun errorReply(): TypedErrorReply = TypedErrorReply()
}

/** OpenAI `/v1/moderations` stubs. */
public class ModerationStub internal constructor(
    client: MokksyClient,
) : ProviderStub<ModerationStub, InputSpec, TypedErrorReply>(client, "/v1/moderations", "openai") {
    override fun newInstance(): ModerationStub = ModerationStub(client)

    override fun spec(definition: Definition): InputSpec = InputSpec(definition)

    override fun errorReply(): TypedErrorReply = TypedErrorReply()

    public suspend infix fun reply(block: ModerationReply.() -> Unit): RegisteredStub {
        val reply = ModerationReply().apply(block)
        require(reply.flagged != null || reply.categories.isNotEmpty()) { "Reply needs a flag or a category" }
        return answer("openai.moderation", reply) {
            if (reply.flagged == true) put("flagged", true)
            put("categories", JsonArray(reply.categories))
        }
    }
}
