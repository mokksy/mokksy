package dev.mokksy.kotlin.client.ollama

import dev.mokksy.kotlin.client.ChatApi
import dev.mokksy.kotlin.client.MokksyServer
import dev.mokksy.kotlin.client.RegisteredStub
import dev.mokksy.kotlin.client.Stub
import dev.mokksy.kotlin.client.matcher
import dev.mokksy.kotlin.client.rows
import dev.mokksy.kotlin.client.strings
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.put
import kotlin.time.Duration

/** Ollama endpoints; obtain with [MokksyServer.ollama]. */
public class Ollama internal constructor(
    private val server: MokksyServer,
) {
    public fun chat(): OllamaChatStub = OllamaChatStub(server)

    public fun generate(): OllamaGenerateStub = OllamaGenerateStub(server)

    public fun embed(): OllamaEmbedStub = OllamaEmbedStub(server)
}

/**
 * Shared matchers and replies of the Ollama `/api/chat` and `/api/generate` stubs (streams as NDJSON).
 * Use [OllamaChatStub], [OllamaGenerateStub] or, for `/api/embed`, [OllamaEmbedStub].
 */
@Suppress("AbstractClassCanBeConcreteClass")
public abstract class OllamaStub<S : OllamaStub<S>> internal constructor(
    server: MokksyServer,
    path: String,
    private val kind: String,
) : Stub<S>(server, path) {
    public fun model(value: String): S = matchValue("/model", value)

    public fun temperature(value: Double): S = matchNear("/options/temperature", value)

    public fun seed(value: Int): S = matchValue("/options/seed", value)

    public fun topP(value: Double): S = matchNear("/options/top_p", value)

    public fun topK(value: Int): S = matchValue("/options/top_k", value)

    public fun maxOutputTokens(value: Long): S = matchValue("/options/num_predict", value)

    public fun stream(value: Boolean): S = matchEquals("/stream", value.toString())

    public fun delayBetweenChunks(value: Duration): S = derive { copy(chunkDelay = value) }

    init {
        errorPriority = 1
        errorMatch = listOf(matcher("method", "equals", JsonPrimitive("POST")))
    }

    /** Answers `stream: false` only; a request without the flag streams (Ollama default). */
    public suspend fun replyText(text: String): RegisteredStub {
        return replyBuffered {
            put("text", text)
            putToolCalls()
        }
    }

    internal suspend fun replyBuffered(fields: JsonObjectBuilder.() -> Unit): RegisteredStub =
        send(
            kind,
            extraMatch = listOf(matcher("/stream", "equals", JsonPrimitive(false))),
            fields = fields,
        )

    /** Answers `stream: true` or no flag. */
    public suspend fun replyStream(chunks: List<String>): RegisteredStub {
        return send("$kind.stream", extraMatch = listOf(matcher("/stream", "equalsOrMissing", JsonPrimitive(true)))) {
            put("chunks", strings(chunks))
            putToolCalls()
            putChunkDelay(chunkDelay)
        }
    }
}

/** Ollama `/api/chat` stub. */
public class OllamaChatStub internal constructor(
    server: MokksyServer,
) : OllamaStub<OllamaChatStub>(server, "/api/chat", "ollama.chat"),
    ChatApi<OllamaChatStub> {
    override fun newInstance(): Stub<OllamaChatStub> = OllamaChatStub(server)

    override fun userMessageContains(text: String): OllamaChatStub =
        matchContains("/messages/[role=user]/content", text)

    override fun systemMessageContains(text: String): OllamaChatStub =
        matchContains("/messages/[role=system]/content", text)

    /**
     * The history holds a result of the tool `name`, sent as `tool_name`; LangChain4j does not send
     * it.
     */
    public fun toolResult(name: String): OllamaChatStub =
        matchValue("/messages/[role=tool]/tool_name", name)

    /** A tool result in the history contains `text`. */
    override fun toolResultContains(text: String): OllamaChatStub =
        matchContains("/messages/[role=tool]/content", text)

    override fun toolCall(
        name: String,
        arguments: String,
        id: String?,
    ): OllamaChatStub = addToolCall(name, arguments, id)

    /** Answers `stream: false` only; for a stream, use `replyStream(emptyList())`. */
    override suspend fun replyToolCalls(): RegisteredStub {
        requireToolCalls()
        return replyBuffered { putToolCalls() }
    }
}

/** Ollama `/api/generate` stub. */
public class OllamaGenerateStub internal constructor(
    server: MokksyServer,
) : OllamaStub<OllamaGenerateStub>(server, "/api/generate", "ollama.generate") {
    override fun newInstance(): Stub<OllamaGenerateStub> = OllamaGenerateStub(server)

    public fun promptContains(text: String): OllamaGenerateStub = matchContains("/prompt", text)

    public fun systemContains(text: String): OllamaGenerateStub = matchContains("/system", text)
}

/** Ollama `/api/embed` stub. */
public class OllamaEmbedStub internal constructor(
    server: MokksyServer,
) : Stub<OllamaEmbedStub>(server, "/api/embed") {
    override fun newInstance(): Stub<OllamaEmbedStub> = OllamaEmbedStub(server)

    public fun model(value: String): OllamaEmbedStub = matchValue("/model", value)

    public fun inputContains(text: String): OllamaEmbedStub = matchContains("/input", text)

    public suspend fun replyEmbeddings(vararg vectors: FloatArray): RegisteredStub {
        return send("ollama.embed") { put("embeddings", rows(vectors)) }
    }
}
