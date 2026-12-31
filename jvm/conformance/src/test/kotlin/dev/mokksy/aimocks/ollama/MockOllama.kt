package dev.mokksy.aimocks.ollama

import dev.mokksy.aimocks.core.EmbeddingUtils
import dev.mokksy.aimocks.shim.ShimServer
import dev.mokksy.aimocks.shim.collectBlocking
import dev.mokksy.aimocks.shim.java
import dev.mokksy.client.Match
import dev.mokksy.client.Stub
import dev.mokksy.client.ollama.OllamaChatStub
import dev.mokksy.client.ollama.OllamaEmbedStub
import dev.mokksy.client.ollama.OllamaGenerateStub
import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.json.Json
import kotlin.time.Duration

/** Legacy `MockOllama` facade over the Rust server. */
open class MockOllama(
    port: Int = 0,
    verbose: Boolean = true,
) : ShimServer(port, verbose) {
    @Suppress("UNUSED_PARAMETER")
    fun chat(name: String? = null, block: OllamaRequestSpec.() -> Unit): OllamaStep =
        OllamaStep(OllamaRequestSpec(server.ollama().chat()).apply(block).stub)

    @Suppress("UNUSED_PARAMETER")
    fun generate(name: String? = null, block: OllamaRequestSpec.() -> Unit): OllamaStep =
        OllamaStep(OllamaRequestSpec(server.ollama().generate()).apply(block).stub)

    @Suppress("UNUSED_PARAMETER")
    fun embed(name: String? = null, block: OllamaEmbedRequestSpec.() -> Unit): OllamaEmbedStep =
        OllamaEmbedRequestSpec(server.ollama().embed()).apply(block).let { OllamaEmbedStep(it.stub, it.inputs) }
}

/** Reduced legacy typed request, as seen by shimmed predicates. */
data class OllamaChatRequest(val stream: Boolean = false)

class OllamaRequestSpec(internal var stub: Stub<*>) {
    var model: String? = null
        set(v) { field = v; v?.let { match("/model", it) } }
    var seed: Int? = null
        set(v) { field = v; v?.let { match("/options/seed", it) } }
    var temperature: Double? = null
        set(v) { field = v; v?.let { match("/options/temperature", Match.near(it)) } }
    var topP: Double? = null
        set(v) { field = v; v?.let { match("/options/top_p", Match.near(it)) } }
    var topK: Long? = null
        set(v) { field = v; v?.let { match("/options/top_k", it) } }
    var maxTokens: Long? = null
        set(v) { field = v; v?.let { match("/options/num_predict", it) } }
    var stream: Boolean? = null
        set(v) { field = v; v?.let { match("/stream", it) } }
    var template: String? = null

    private fun match(pointer: String, value: Any) { stub = stub.body(pointer, value) }

    fun seed(v: Int) { seed = v }

    fun stream(v: Boolean) { stream = v }

    fun requestBodyContains(text: String) { stub = stub.bodyContains(text) }

    /** Typed predicates cannot cross the process boundary; only the `stream` flag is inferred, by probing. */
    fun requestMatchesPredicate(predicate: (OllamaChatRequest) -> Boolean) {
        stream = listOf(true, false).filter { predicate(OllamaChatRequest(stream = it)) }
            .singleOrNull() ?: error("predicate must constrain exactly one stream value; the shim cannot enforce more")
    }

    fun userMessageContains(text: String) {
        stub = when (val current = stub) {
            is OllamaChatStub -> current.userMessageContains(text)
            is OllamaGenerateStub -> current.promptContains(text)
            else -> current
        }
    }

    fun systemMessageContains(text: String) {
        stub = when (val current = stub) {
            is OllamaChatStub -> current.systemMessageContains(text)
            is OllamaGenerateStub -> current.systemContains(text)
            else -> current
        }
    }
}

class OllamaEmbedRequestSpec(internal var stub: OllamaEmbedStub) {
    var model: String? = null
        set(v) { field = v; v?.let { stub = stub.model(it) } }
    var truncate: Boolean? = null
    var options: Map<String, String>? = null
    var keepAlive: String? = null
    internal val inputs = mutableListOf<String>()
    var stringInput: String? = null
        set(v) { field = v; v?.let { inputs += it; stub = stub.inputContains(it) } }
    var stringListInput: List<String>? = null
        set(v) { field = v; v?.forEach { inputs += it; stub = stub.inputContains(it) } }
}

class OllamaReply {
    var assistantContent: String = ""
    var responseContent: String = ""
    var thinking: String? = null
    var finishReason: String? = null
    var doneReason: String? = null
    var delay: Duration = Duration.ZERO
    internal var tools: List<Map<String, Any>>? = null

    fun content(text: String) {
        assistantContent = text
        responseContent = text
    }

    fun thinking(text: String) { thinking = text }

    fun toolCalls(calls: List<Map<String, Any>>) { tools = calls }

    fun doneReason(reason: String) { doneReason = reason }
}

class OllamaStreamReply {
    var responseChunks: List<String>? = null
    var responseFlow: Flow<String>? = null
    var delay: Duration = Duration.ZERO
    var delayBetweenChunks: Duration = Duration.ZERO
    var finishReason: String? = null
    var doneReason: String? = null

    fun doneReason(reason: String) { doneReason = reason }
}

class OllamaStep(private val stub: Stub<*>) {
    infix fun responds(block: OllamaReply.() -> Unit) {
        val r = OllamaReply().apply(block)
        val text = r.assistantContent.ifEmpty { r.responseContent }
        when (stub) {
            is OllamaChatStub -> stub.replyText(text) { reply ->
                r.tools.orEmpty().forEach { call ->
                    @Suppress("UNCHECKED_CAST")
                    val arguments = (call["arguments"] as Map<String, Any?>?).orEmpty()
                    reply.toolCall(call.getValue("name").toString(), arguments, call["id"]?.toString())
                }
                reply.delay(r.delay.java())
            }
            is OllamaGenerateStub -> {
                require(r.tools.isNullOrEmpty()) { "tool calls are chat-only" }
                stub.replyText(text) { it.delay(r.delay.java()) }
            }
            else -> error("not an Ollama stub: $stub")
        }
    }

    infix fun respondsStream(block: OllamaStreamReply.() -> Unit) {
        val r = OllamaStreamReply().apply(block)
        val chunks =
            r.responseChunks ?: requireNotNull(r.responseFlow) { "responseChunks or responseFlow" }.collectBlocking()
        when (stub) {
            is OllamaChatStub ->
                stub.replyStream(chunks) { it.delay(r.delay.java()).chunkDelay(r.delayBetweenChunks.java()) }
            is OllamaGenerateStub ->
                stub.replyStream(chunks) { it.delay(r.delay.java()).chunkDelay(r.delayBetweenChunks.java()) }
            else -> error("not an Ollama stub: $stub")
        }
    }
}

class OllamaEmbedReply {
    var delay: Duration = Duration.ZERO
    var model: String? = null
    internal var rows: List<List<Float>> = emptyList()

    fun embeddings(vararg vectors: List<Float>) { rows = vectors.toList() }

    fun embeddings(vectors: List<List<Float>>) { rows = vectors }
}

class OllamaEmbedStep(private val stub: OllamaEmbedStub, private val inputs: List<String>) {
    infix fun responds(block: OllamaEmbedReply.() -> Unit) {
        val r = OllamaEmbedReply().apply(block)
        // legacy default: deterministic embeddings derived from the input text
        val rows = r.rows.ifEmpty { inputs.map { EmbeddingUtils.generateEmbedding(it) } }
        stub.replyEmbeddings(rows.map { it.toFloatArray() }) { it.delay(r.delay.java()) }
    }
}

internal val prettyJson = Json { prettyPrint = false }
