@file:Suppress("TooManyFunctions")

package dev.mokksy.kotlin.client.gemini

import dev.mokksy.kotlin.client.MokksyServer
import dev.mokksy.kotlin.client.RegisteredStub
import dev.mokksy.kotlin.client.Stub
import dev.mokksy.kotlin.client.strings
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.time.Duration

/**
 * Gemini endpoints; obtain with [MokksyServer.gemini]. [model] targets the official Developer API routes by model,
 * [generate] and [stream] take a concrete route such as [GeminiStub.vertexPath].
 */
public class Gemini internal constructor(
    private val server: MokksyServer,
) {
    /**
     * Stubs for [model] at `/v1beta/models/{model}:generateContent` and `:streamGenerateContent`;
     * [GeminiStub.replyText] and [GeminiStub.replyError] answer the first, [GeminiStub.replyStream] the second.
     * [apiVersion] is the SDK's, `v1beta` by default.
     */
    public fun model(
        model: String,
        apiVersion: String = "v1beta",
    ): GeminiStub = GeminiStub(server, "/$apiVersion/models/$model", model)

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

    init {
        errorPriority = 1
        if (model != null) errorPathSuffix = ":generateContent"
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
        return send("gemini.generate", if (model != null) ":generateContent" else "") {
            put("toolCalls", JsonArray(toolCalls))
            finishReason?.let { put("finishReason", it) }
            modelVersion?.let { put("model", it) }
        }
    }

    public suspend fun replyText(text: String): RegisteredStub {
        return send("gemini.generate", if (model != null) ":generateContent" else "") {
            put("text", text)
            if (toolCalls.isNotEmpty()) put("toolCalls", JsonArray(toolCalls))
            finishReason?.let { put("finishReason", it) }
            modelVersion?.let { put("model", it) }
        }
    }

    public suspend fun replyStream(chunks: List<String>): RegisteredStub {
        return send("gemini.generate.stream", if (model != null) ":streamGenerateContent" else "") {
            put("chunks", strings(chunks))
            if (toolCalls.isNotEmpty()) put("toolCalls", JsonArray(toolCalls))
            finishReason?.let { put("finishReason", it) }
            modelVersion?.let { put("model", it) }
            putChunkDelay(chunkDelay)
        }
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
