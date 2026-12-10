@file:Suppress("TooManyFunctions")

package dev.mokksy.client.kt.genai

import dev.mokksy.client.kt.MokksyServer
import dev.mokksy.client.kt.RegisteredStub
import dev.mokksy.client.kt.Stub
import dev.mokksy.client.kt.strings
import kotlinx.serialization.json.put
import kotlin.time.Duration

/** Gemini endpoints at concrete routes, see [GenaiStub.vertexPath]; obtain with [MokksyServer.genai]. */
public class Genai internal constructor(
    private val server: MokksyServer,
) {
    /** `generateContent` stub at the given route; reply with [GenaiStub.replyText]. */
    public fun generate(path: String): GenaiStub = GenaiStub(server, path)

    /** `streamGenerateContent` stub (SSE) at the given route; reply with [GenaiStub.replyStream]. */
    public fun stream(path: String): GenaiStub = GenaiStub(server, path)
}

/**
 * Gemini `generateContent` / `streamGenerateContent` stubs. The route embeds project, location and
 * model, so pass the concrete path (see [vertexPath]).
 */
public class GenaiStub internal constructor(
    server: MokksyServer,
    path: String,
) : Stub<GenaiStub>(server, path) {
    private var finishReason: String? = null
    private var modelVersion: String? = null
    internal var chunkDelay = Duration.ZERO
        private set

    public fun temperature(value: Double): GenaiStub = matchNear("/generationConfig/temperature", value)

    public fun topP(value: Double): GenaiStub = matchNear("/generationConfig/topP", value)

    public fun topK(value: Double): GenaiStub = matchNear("/generationConfig/topK", value)

    public fun seed(value: Long): GenaiStub = matchValue("/generationConfig/seed", value)

    public fun maxOutputTokens(value: Long): GenaiStub = matchValue("/generationConfig/maxOutputTokens", value)

    public fun systemMessageContains(text: String): GenaiStub = matchContains("/systemInstruction", text)

    public fun userMessageContains(text: String): GenaiStub = matchContains("/contents/[role=user]/parts", text)

    public fun finishReason(value: String): GenaiStub = apply { finishReason = value }

    public fun modelVersion(value: String): GenaiStub = apply { modelVersion = value }

    public fun delayBetweenChunks(value: Duration): GenaiStub = apply { chunkDelay = value }

    public suspend fun replyText(text: String): RegisteredStub {
        return send("genai.generate") {
            put("text", text)
            finishReason?.let { put("finishReason", it) }
            modelVersion?.let { put("model", it) }
        }
    }

    public suspend fun replyStream(chunks: List<String>): RegisteredStub {
        return send("genai.generate.stream") {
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
