@file:Suppress("TooManyFunctions")

package dev.mokksy.kotlin.client.gemini

import dev.mokksy.kotlin.client.ChatSpec
import dev.mokksy.kotlin.client.ChatStub
import dev.mokksy.kotlin.client.Definition
import dev.mokksy.kotlin.client.GeminiReply
import dev.mokksy.kotlin.client.GeminiStreamReply
import dev.mokksy.kotlin.client.Match
import dev.mokksy.kotlin.client.MessagePaths
import dev.mokksy.kotlin.client.Matched
import dev.mokksy.kotlin.client.MokksyClient
import dev.mokksy.kotlin.client.ProviderStub
import dev.mokksy.kotlin.client.RegisteredStub
import dev.mokksy.kotlin.client.ReplyOptions
import dev.mokksy.kotlin.client.RequestSpec
import dev.mokksy.kotlin.client.Route
import dev.mokksy.kotlin.client.SamplingPaths
import dev.mokksy.kotlin.client.TypedErrorReply
import dev.mokksy.kotlin.client.embeddings
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

private val SAMPLING =
    SamplingPaths(
        "/generationConfig/temperature",
        "/generationConfig/topP",
        "/generationConfig/maxOutputTokens",
    )
private val MESSAGES =
    MessagePaths("/contents/[role=user]/parts", "/systemInstruction", "/contents/*/parts/*/functionResponse/response")

// `Regex.escape` quotes with `\Q..\E`, which the server's regex syntax lacks
private val regexMetacharacters = Regex("""[.*+?^${'$'}{}()|\[\]\\]""")

private fun escape(text: String) = text.replace(regexMetacharacters) { "\\" + it.value }

/** The route of [verb] under `.../models/`, on any model unless one is given; a `(a|b)` verb answers either. */
private fun route(
    models: String,
    model: String?,
    verb: String,
): Route =
    if (model != null && !verb.startsWith("(")) {
        Route("$models$model:$verb")
    } else {
        Route(escape(models) + (model?.let(::escape) ?: "[^/:]+") + ":$verb", isRegex = true)
    }

/**
 * Gemini endpoints; obtain with [MokksyClient.gemini]. The Developer API, or Vertex AI after [vertex]. `apiVersion` is
 * the SDK's: `v1` by default, `v1beta1` on Vertex AI.
 */
public class Gemini internal constructor(
    private val client: MokksyClient,
    private val resource: String,
    private val defaultApiVersion: String,
) {
    /**
     * Vertex AI routes of [project] in [location].
     *
     * ```kotlin
     * mokksy.gemini.vertex("p", "us-central1").generateContent { model = "gemini-2.0-flash" } replyText "Hi"
     * ```
     */
    public fun vertex(
        project: String,
        location: String,
    ): Gemini = Gemini(client, "/projects/$project/locations/$location/publishers/google", "v1beta1")

    /** `generateContent` and `streamGenerateContent`; any model unless the block sets one. */
    public fun generateContent(): GeminiStub = generateContent(defaultApiVersion)

    public fun generateContent(apiVersion: String): GeminiStub = GeminiStub(client, models(apiVersion))

    public fun generateContent(block: GeminiSpec.() -> Unit): GeminiStub = generateContent()(block)

    public fun generateContent(
        apiVersion: String,
        block: GeminiSpec.() -> Unit,
    ): GeminiStub = generateContent(apiVersion)(block)

    /** One stub for `embedContent`, `batchEmbedContents` and Vertex AI `predict`. */
    public fun embedContent(): GeminiEmbedStub = embedContent(defaultApiVersion)

    public fun embedContent(apiVersion: String): GeminiEmbedStub = GeminiEmbedStub(client, models(apiVersion))

    public fun embedContent(block: GeminiEmbedSpec.() -> Unit): GeminiEmbedStub = embedContent()(block)

    public fun embedContent(
        apiVersion: String,
        block: GeminiEmbedSpec.() -> Unit,
    ): GeminiEmbedStub = embedContent(apiVersion)(block)

    /** `countTokens`. */
    public fun countTokens(): GeminiCountTokensStub = countTokens(defaultApiVersion)

    public fun countTokens(apiVersion: String): GeminiCountTokensStub =
        GeminiCountTokensStub(client, models(apiVersion))

    public fun countTokens(block: GeminiModelSpec.() -> Unit): GeminiCountTokensStub = countTokens()(block)

    public fun countTokens(
        apiVersion: String,
        block: GeminiModelSpec.() -> Unit,
    ): GeminiCountTokensStub = countTokens(apiVersion)(block)

    private fun models(apiVersion: String) = "/$apiVersion$resource/models/"
}

/** A `generateContent` request. */
public class GeminiSpec internal constructor(
    definition: Definition,
) : ChatSpec(definition, SAMPLING, MESSAGES) {
    /** The model of the route, also the model version of the reply; any model unless set. */
    override var model: String?
        get() = definition.model
        set(value) {
            definition = definition.copy(model = value)
        }

    public var topK: Double? by Matched("/generationConfig/topK") { Match.near(it) }

    public var seed: Long? by Matched("/generationConfig/seed")

    /** The history holds a result of the function [name]. It stays there on later turns, so consider `once()`. */
    public fun toolResult(name: String): Unit = body("/contents/*/parts/*/functionResponse/name", name)
}

/** Gemini `generateContent` and `streamGenerateContent`; the model is part of the path. */
public class GeminiStub internal constructor(
    client: MokksyClient,
    path: String,
) : ChatStub<GeminiStub, GeminiSpec, GeminiReply, GeminiStreamReply, TypedErrorReply>(
        client,
        path,
        "gemini.generate",
        false,
    ) {
    override fun newInstance(): GeminiStub = GeminiStub(client, path)

    override fun spec(definition: Definition): GeminiSpec = GeminiSpec(definition)

    override fun wholeReply(): GeminiReply = GeminiReply()

    override fun streamedReply(): GeminiStreamReply = GeminiStreamReply()

    override fun errorReply(): TypedErrorReply = TypedErrorReply()

    override fun route(stream: Boolean): Route =
        route(path, definition.model, if (stream) "streamGenerateContent" else "generateContent")

    override fun errorRoute(): Route = route(path, definition.model, "(generateContent|streamGenerateContent)")

    // a reply's exact path already beats the error's regular expression
    override val errorOffset: Boolean get() = false

    override fun validate(reply: GeminiReply) {
        val content = reply.text != null || reply.toolCalls.isNotEmpty() || reply.gemini.parts.isNotEmpty()
        if (reply.blockReason == null) {
            require(content) { "Reply needs text, a tool call, a part or a blockReason" }
        } else {
            require(!content) { "A blocked prompt has no content" }
        }
    }

    override fun validateStream(
        reply: GeminiStreamReply,
        chunks: List<String>,
    ) {
        if (reply.blockReason != null) {
            require(chunks.isEmpty() && reply.toolCalls.isEmpty() && reply.gemini.parts.isEmpty()) {
                "A blocked prompt has no content"
            }
        }
    }
}

/** A request whose model is part of the path. */
public open class GeminiModelSpec internal constructor(
    definition: Definition,
) : RequestSpec(definition) {
    /** Any model unless set. */
    public var model: String?
        get() = definition.model
        set(value) {
            definition = definition.copy(model = value)
        }
}

/** An embedding request. */
public class GeminiEmbedSpec internal constructor(
    definition: Definition,
) : GeminiModelSpec(definition) {
    /** E.g. `RETRIEVAL_QUERY`. */
    public var taskType: String? by Matched("/**/{taskType,task_type}")

    public var outputDimensionality: Int? by Matched("/**/outputDimensionality")

    /** Some input contains [text]. */
    public fun inputContains(text: String): Unit =
        body("/**/{parts,instances}/*/{text,content}", Match.contains(text))
}

private const val EMBED_VERBS = "(embedContent|batchEmbedContents|predict)"

/**
 * Gemini embeddings on the Developer API and Vertex AI.
 *
 * ```kotlin
 * mokksy.gemini.embedContent { taskType = "RETRIEVAL_QUERY" }.replyEmbeddings(floatArrayOf(0.1f, 0.2f))
 * ```
 */
public class GeminiEmbedStub internal constructor(
    client: MokksyClient,
    path: String,
) : ProviderStub<GeminiEmbedStub, GeminiEmbedSpec, TypedErrorReply>(client, path, "gemini") {
    override fun newInstance(): GeminiEmbedStub = GeminiEmbedStub(client, path)

    override fun spec(definition: Definition): GeminiEmbedSpec = GeminiEmbedSpec(definition)

    override fun errorReply(): TypedErrorReply = TypedErrorReply()

    override fun errorRoute(): Route = route(path, definition.model, EMBED_VERBS)

    /** One vector per input, in order. */
    public suspend fun replyEmbeddings(vararg vectors: FloatArray): RegisteredStub = replyEmbeddings(*vectors) {}

    public suspend fun replyEmbeddings(
        vararg vectors: FloatArray,
        block: ReplyOptions.() -> Unit,
    ): RegisteredStub {
        val embeddings = embeddings(vectors)
        return answer("gemini.embed", ReplyOptions().apply(block), errorRoute()) { put("embeddings", embeddings) }
    }
}

/** Gemini `countTokens`. */
public class GeminiCountTokensStub internal constructor(
    client: MokksyClient,
    path: String,
) : ProviderStub<GeminiCountTokensStub, GeminiModelSpec, TypedErrorReply>(client, path, "gemini") {
    override fun newInstance(): GeminiCountTokensStub = GeminiCountTokensStub(client, path)

    override fun spec(definition: Definition): GeminiModelSpec = GeminiModelSpec(definition)

    override fun errorReply(): TypedErrorReply = TypedErrorReply()

    override fun errorRoute(): Route = route(path, definition.model, "countTokens")

    public suspend infix fun reply(totalTokens: Long): RegisteredStub = count(totalTokens, null, ReplyOptions())

    public suspend fun reply(
        totalTokens: Long,
        cachedContentTokenCount: Long,
    ): RegisteredStub = count(totalTokens, cachedContentTokenCount, ReplyOptions())

    public suspend fun reply(
        totalTokens: Long,
        block: ReplyOptions.() -> Unit,
    ): RegisteredStub = count(totalTokens, null, ReplyOptions().apply(block))

    public suspend fun reply(
        totalTokens: Long,
        cachedContentTokenCount: Long,
        block: ReplyOptions.() -> Unit,
    ): RegisteredStub = count(totalTokens, cachedContentTokenCount, ReplyOptions().apply(block))

    private suspend fun count(
        totalTokens: Long,
        cached: Long?,
        options: ReplyOptions,
    ): RegisteredStub {
        require(totalTokens >= 0 && (cached == null || cached >= 0)) { "Token counts must not be negative" }
        val body =
            buildJsonObject {
                put("totalTokens", totalTokens)
                cached?.let { put("cachedContentTokenCount", it) }
            }
        return answer("raw", options, errorRoute()) { put("body", body.toString()) }
    }
}
