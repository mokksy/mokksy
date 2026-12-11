@file:Suppress("TooManyFunctions")

package dev.mokksy.client.kt.gemini

import dev.mokksy.client.kt.MokksyServer
import dev.mokksy.client.kt.RegisteredStub
import dev.mokksy.client.kt.Stub
import dev.mokksy.client.kt.strings
import kotlinx.serialization.json.put
import kotlin.time.Duration

/** Gemini endpoints at concrete routes, see [GeminiStub.vertexPath]; obtain with [MokksyServer.gemini]. */
public class Gemini internal constructor(
    private val server: MokksyServer,
) {
    /** `generateContent` stub at the given route; reply with [GeminiStub.replyText]. */
    public fun generate(path: String): GeminiStub = GeminiStub(server, path)

    /** `streamGenerateContent` stub (SSE) at the given route; reply with [GeminiStub.replyStream]. */
    public fun stream(path: String): GeminiStub = GeminiStub(server, path)
}

/**
 * Gemini `generateContent` / `streamGenerateContent` stubs. The route embeds project, location and
 * model, so pass the concrete path (see [vertexPath]).
 */
public class GeminiStub internal constructor(
    server: MokksyServer,
    path: String,
) : Stub<GeminiStub>(server, path) {
    private var finishReason: String? = null
    private var modelVersion: String? = null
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

    public suspend fun replyText(text: String): RegisteredStub {
        return send("gemini.generate") {
            put("text", text)
            finishReason?.let { put("finishReason", it) }
            modelVersion?.let { put("model", it) }
        }
    }

    public suspend fun replyStream(chunks: List<String>): RegisteredStub {
        return send("gemini.generate.stream") {
            put("chunks", strings(chunks))
            finishReason?.let { put("finishReason", it) }
            modelVersion?.let { put("model", it) }
            put("chunkDelayMs", chunkDelay.inWholeMilliseconds)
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
