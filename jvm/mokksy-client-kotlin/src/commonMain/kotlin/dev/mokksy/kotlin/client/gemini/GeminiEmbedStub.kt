package dev.mokksy.kotlin.client.gemini

import dev.mokksy.kotlin.client.MokksyServer
import dev.mokksy.kotlin.client.RegisteredStub
import dev.mokksy.kotlin.client.Stub
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonArray
import kotlinx.serialization.json.buildJsonArray

private const val ROUTES = ":(embedContent|batchEmbedContents|predict)"

/**
 * Gemini embeddings: one stub for `embedContent`, `batchEmbedContents` and Vertex AI `predict`;
 * obtain with
 * [Gemini.embed].
 *
 * ```kotlin
 * mokksy.gemini().embed("gemini-embedding-001")
 *     .taskType("RETRIEVAL_QUERY")
 *     .replyEmbeddings(floatArrayOf(0.1f, 0.2f))
 * ```
 */
public class GeminiEmbedStub internal constructor(
    server: MokksyServer,
    path: String,
) : Stub<GeminiEmbedStub>(server, path) {
    override fun newInstance(): Stub<GeminiEmbedStub> = GeminiEmbedStub(server, path)

    init {
        errorPathSuffix = ROUTES
        errorPriority = 1
    }

    /** E.g. `RETRIEVAL_QUERY`. */
    public fun taskType(value: String): GeminiEmbedStub =
        matchValue("/**/{taskType,task_type}", value)

    public fun outputDimensionality(value: Int): GeminiEmbedStub =
        matchValue("/**/outputDimensionality", value)

    /** Some input contains [text]. */
    public fun inputContains(text: String): GeminiEmbedStub =
        matchContains("/**/{parts,instances}/*/{text,content}", text)

    /** One vector per input, in order. */
    public suspend fun replyEmbeddings(
        first: FloatArray,
        vararg rest: FloatArray,
    ): RegisteredStub =
        send("gemini.embed", ROUTES) {
            put(
                "embeddings",
                buildJsonArray {
                    (listOf(first) + rest).forEach { row ->
                        addJsonArray { row.forEach { add(it) } }
                    }
                },
            )
        }
}
