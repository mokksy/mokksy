@file:Suppress("TooManyFunctions")

package dev.mokksy.kotlin.client.gemini

import dev.mokksy.kotlin.client.MokksyServer
import dev.mokksy.kotlin.client.RegisteredStub
import dev.mokksy.kotlin.client.Stub
import dev.mokksy.kotlin.client.strings
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.time.Duration

/**
 * Gemini endpoints; obtain with [MokksyServer.gemini]. [model] targets the official Developer API routes by model,
 * [generate] and [stream] take a concrete route such as [GeminiStub.vertexPath]. [vertex] returns
 * the same group
 * for Vertex AI.
 */
public class Gemini internal constructor(
    private val server: MokksyServer,
    private val resource: String = "",
    private val defaultApiVersion: String = "v1",
) {
    /**
     * Vertex AI routes of [project] in [location]; their `apiVersion` is `v1beta1` by default, like
     * the SDK's.
     *
     * ```kotlin
     * mokksy.gemini().vertex("p", "us-central1").model("gemini-2.0-flash").replyText("Hi")
     * ```
     */
    public fun vertex(
        project: String,
        location: String,
    ): Gemini =
        Gemini(server, "/projects/$project/locations/$location/publishers/google", "v1beta1")

    /**
     * Stubs for [model] at `/{apiVersion}/models/{model}:generateContent` and `:streamGenerateContent`;
     * [GeminiStub.replyText] answers the first, [GeminiStub.replyStream] the second,
     * [GeminiStub.replyError] both.
     * [apiVersion] is the SDK's: `v1` by default, `v1beta1` on Vertex AI.
     */
    public fun model(
        model: String,
        apiVersion: String = defaultApiVersion,
    ): GeminiStub = GeminiStub(server, path(model, apiVersion), model)

    /** Embedding stubs for [model]. */
    public fun embed(
        model: String,
        apiVersion: String = defaultApiVersion,
    ): GeminiEmbedStub = GeminiEmbedStub(server, path(model, apiVersion))

    private fun path(
        model: String,
        apiVersion: String,
    ) = "/$apiVersion$resource/models/$model"

    /** `generateContent` stub at the given route; reply with [GeminiStub.replyText]. */
    public fun generate(path: String): GeminiStub = GeminiStub(server, path)

    /** `streamGenerateContent` stub (SSE) at the given route; reply with [GeminiStub.replyStream]. */
    public fun stream(path: String): GeminiStub = GeminiStub(server, path)
}

/**
 * Gemini `generateContent` / `streamGenerateContent` stubs. Obtain by model with [Gemini.model], or with a
 * concrete path (see [vertexPath]) that already names the action.
 */
public class GeminiStub internal constructor(
    server: MokksyServer,
    path: String,
    private val model: String? = null,
) : Stub<GeminiStub>(server, path) {
    private var finishReason: String? = null
    private var modelVersion: String? = model
    private val toolCalls = mutableListOf<JsonObject>()
    private val parts = mutableListOf<JsonElement>()
    private val safetyRatings = mutableListOf<JsonObject>()
    private var usage: JsonObject? = null

    init {
        errorPriority = 1
        errorPathSuffix = suffix(":(generateContent|streamGenerateContent)")
    }
    internal var chunkDelay = Duration.ZERO
        private set

    public fun temperature(value: Double): GeminiStub = matchNear("/generationConfig/temperature", value)

    public fun topP(value: Double): GeminiStub = matchNear("/generationConfig/topP", value)

    public fun topK(value: Double): GeminiStub = matchNear("/generationConfig/topK", value)

    public fun seed(value: Long): GeminiStub = matchValue("/generationConfig/seed", value)

    public fun maxOutputTokens(value: Long): GeminiStub = matchValue("/generationConfig/maxOutputTokens", value)

    public fun systemMessageContains(text: String): GeminiStub = matchContains("/systemInstruction", text)

    public fun userMessageContains(text: String): GeminiStub = matchContains("/contents/[role=user]/parts", text)

    /**
     * The history holds a result of the function [name]. It stays there on later turns, so consider
     * [once].
     */
    public fun toolResult(name: String): GeminiStub =
        matchValue("/contents/*/parts/*/functionResponse/name", name)

    /** The history holds a function result containing [text]. */
    public fun toolResultContains(text: String): GeminiStub =
        matchContains("/contents/*/parts/*/functionResponse/response", text)

    /** `usageMetadata` fields that replace the computed counts, e.g. `thoughtsTokenCount`. */
    public fun usage(value: JsonObject): GeminiStub = apply { usage = value }

    /** Adds a `SafetyRating` to the candidate, or to `promptFeedback` of a blocked prompt. */
    public fun safetyRating(
        category: String,
        probability: String,
    ): GeminiStub = apply {
        safetyRatings +=
            buildJsonObject {
                put("category", category)
                put("probability", probability)
            }
    }

    /**
     * Adds a raw `Part` object, sent before the text, e.g. `inlineData` or a `thoughtSignature`.
     */
    public fun part(json: String): GeminiStub = apply { parts += Json.parseToJsonElement(json) }

    public fun finishReason(value: String): GeminiStub = apply { finishReason = value }

    public fun modelVersion(value: String): GeminiStub = apply { modelVersion = value }

    public fun delayBetweenChunks(value: Duration): GeminiStub = apply { chunkDelay = value }

    /** Adds a function call with JSON object arguments, e.g. `toolCall("weather", "{}")`. */
    public fun toolCall(name: String, arguments: String): GeminiStub = apply {
        toolCalls += buildJsonObject {
            put("name", name)
            put("arguments", Json.parseToJsonElement(arguments))
        }
    }

    /** Replies with the calls added by [toolCall]. */
    public suspend fun replyToolCalls(): RegisteredStub {
        check(toolCalls.isNotEmpty()) { "call toolCall(...) before replyToolCalls()" }
        return generate {}
    }

    /** Replies with the parts added by [part]. */
    public suspend fun replyParts(): RegisteredStub {
        check(parts.isNotEmpty()) { "call part(...) before replyParts()" }
        return generate {}
    }

    public suspend fun replyText(text: String): RegisteredStub = generate { put("text", text) }

    /** Blocks the prompt: no candidates; `promptFeedback.blockReason` is set, e.g. `SAFETY`. */
    public suspend fun replyBlocked(blockReason: String): RegisteredStub =
        generate { put("blockReason", blockReason) }

    public suspend fun replyStream(chunks: List<String>): RegisteredStub =
        stream { put("chunks", strings(chunks)) }

    /** [replyBlocked] for `streamGenerateContent`. */
    public suspend fun replyBlockedStream(blockReason: String): RegisteredStub =
        stream { put("blockReason", blockReason) }

    /** Answers `countTokens`. */
    public suspend fun replyTokenCount(
        totalTokens: Long,
        cachedContentTokenCount: Long? = null,
    ): RegisteredStub {
        val body =
            buildJsonObject {
                put("totalTokens", totalTokens)
                cachedContentTokenCount?.let { put("cachedContentTokenCount", it) }
            }
        return send("raw", suffix(":countTokens")) { put("body", body.toString()) }
    }

    private suspend fun generate(reply: JsonObjectBuilder.() -> Unit): RegisteredStub =
        send("gemini.generate", suffix(":generateContent")) {
            reply()
            putOptions()
        }

    private suspend fun stream(reply: JsonObjectBuilder.() -> Unit): RegisteredStub =
        send("gemini.generate.stream", suffix(":streamGenerateContent")) {
            reply()
            putOptions()
            putChunkDelay(chunkDelay)
        }

    private fun suffix(action: String) = if (model != null) action else ""

    private fun JsonObjectBuilder.putOptions() {
        if (toolCalls.isNotEmpty()) put("toolCalls", JsonArray(toolCalls))
        if (parts.isNotEmpty()) put("parts", JsonArray(parts))
        if (safetyRatings.isNotEmpty()) put("safetyRatings", JsonArray(safetyRatings))
        usage?.let { put("usage", it) }
        finishReason?.let { put("finishReason", it) }
        modelVersion?.let { put("model", it) }
    }

    public companion object {
        /** Vertex AI route, e.g. `/v1beta1/projects/p/locations/l/publishers/google/models/m:generateContent`. */
        public fun vertexPath(
            apiVersion: String,
            project: String,
            location: String,
            model: String,
            action: String,
        ): String = "/$apiVersion/projects/$project/locations/$location/publishers/google/models/$model:$action"
    }
}
