package dev.mokksy.aimocks.ollama

import dev.mokksy.aimocks.core.EmbeddingUtils
import dev.mokksy.aimocks.shim.ShimServer
import dev.mokksy.aimocks.shim.collectBlocking
import dev.mokksy.aimocks.shim.java
import dev.mokksy.client.ollama.OllamaChatStub
import dev.mokksy.client.ollama.OllamaEmbedStub
import dev.mokksy.client.ollama.OllamaGenerateStub
import dev.mokksy.client.ollama.OllamaStub
import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlin.time.Duration

/** Legacy `MockOllama` facade over the Rust server. */
open class MockOllama(
    port: Int = 0,
    verbose: Boolean = true,
) : ShimServer(port, verbose) {
    @Suppress("UNUSED_PARAMETER")
    fun chat(name: String? = null, block: OllamaRequestSpec.() -> Unit): OllamaStep =
        OllamaStep(server.ollama().chat().also { OllamaRequestSpec(it).apply(block) })

    @Suppress("UNUSED_PARAMETER")
    fun generate(name: String? = null, block: OllamaRequestSpec.() -> Unit): OllamaStep =
        OllamaStep(server.ollama().generate().also { OllamaRequestSpec(it).apply(block) })

    @Suppress("UNUSED_PARAMETER")
    fun embed(name: String? = null, block: OllamaEmbedRequestSpec.() -> Unit): OllamaEmbedStep =
        OllamaEmbedRequestSpec(server.ollama().embed()).apply(block).let { OllamaEmbedStep(it.stub, it.inputs) }
}

/** Reduced legacy typed request, as seen by shimmed predicates. */
data class OllamaChatRequest(val stream: Boolean = false)

class OllamaRequestSpec(private val stub: OllamaStub<*>) {
    var model: String? = null
        set(v) { field = v; v?.let(stub::model) }
    var seed: Int? = null
        set(v) { field = v; v?.let(stub::seed) }
    var temperature: Double? = null
        set(v) { field = v; v?.let(stub::temperature) }
    var topP: Double? = null
        set(v) { field = v; v?.let(stub::topP) }
    var topK: Long? = null
        set(v) { field = v; v?.let { stub.topK(it.toInt()) } }
    var maxTokens: Long? = null
        set(v) { field = v; v?.let { stub.maxOutputTokens(it) } }
    var stream: Boolean? = null
        set(v) { field = v; v?.let(stub::stream) }
    var template: String? = null

    fun seed(v: Int) { seed = v }

    fun stream(v: Boolean) { stream = v }

    fun requestBodyContains(text: String) { stub.bodyContains(text) }

    /** Typed predicates cannot cross the process boundary; only the `stream` flag is inferred, by probing. */
    fun requestMatchesPredicate(predicate: (OllamaChatRequest) -> Boolean) {
        stream = listOf(true, false).filter { predicate(OllamaChatRequest(stream = it)) }
            .singleOrNull() ?: error("predicate must constrain exactly one stream value; the shim cannot enforce more")
    }

    fun userMessageContains(text: String) {
        when (stub) {
            is OllamaChatStub -> stub.userMessageContains(text)
            is OllamaGenerateStub -> stub.promptContains(text)
        }
    }

    fun systemMessageContains(text: String) {
        when (stub) {
            is OllamaChatStub -> stub.systemMessageContains(text)
            is OllamaGenerateStub -> stub.systemContains(text)
        }
    }
}

class OllamaEmbedRequestSpec(internal val stub: OllamaEmbedStub) {
    var model: String? = null
        set(v) { field = v; v?.let(stub::model) }
    var truncate: Boolean? = null
    var options: Map<String, String>? = null
    var keepAlive: String? = null
    internal val inputs = mutableListOf<String>()
    var stringInput: String? = null
        set(v) { field = v; v?.let { inputs += it; stub.inputContains(it) } }
    var stringListInput: List<String>? = null
        set(v) { field = v; v?.forEach { inputs += it; stub.inputContains(it) } }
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

class OllamaStep(private val stub: OllamaStub<*>) {
    infix fun responds(block: OllamaReply.() -> Unit) {
        val r = OllamaReply().apply(block)
        r.tools?.forEach {
            require(stub is OllamaChatStub) { "tool calls are chat-only" }
            stub.toolCall(it.getValue("name").toString(), it["arguments"].toJson().toString(), it["id"]?.toString())
        }
        stub.delay(r.delay.java()).replyText(r.assistantContent.ifEmpty { r.responseContent })
    }

    infix fun respondsStream(block: OllamaStreamReply.() -> Unit) {
        val r = OllamaStreamReply().apply(block)
        val chunks =
            r.responseChunks ?: requireNotNull(r.responseFlow) { "responseChunks or responseFlow" }.collectBlocking()
        stub.delay(r.delay.java()).delayBetweenChunks(r.delayBetweenChunks.java()).replyStream(chunks)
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
        stub.delay(r.delay.java()).replyEmbeddings(*rows.map { it.toFloatArray() }.toTypedArray())
    }
}

private fun Any?.toJson(): JsonElement =
    when (this) {
        null -> JsonNull
        is Map<*, *> -> buildJsonObject { forEach { (k, v) -> put(k.toString(), v.toJson()) } }
        is Iterable<*> -> buildJsonArray { forEach { add(it.toJson()) } }
        is Number -> JsonPrimitive(this)
        is Boolean -> JsonPrimitive(this)
        else -> JsonPrimitive(toString())
    }

internal val prettyJson = Json { prettyPrint = false }
