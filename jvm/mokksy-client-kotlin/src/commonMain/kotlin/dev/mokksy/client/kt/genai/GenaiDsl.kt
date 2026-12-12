package dev.mokksy.client.kt.genai

import dev.mokksy.client.kt.RegisteredStub

import kotlinx.coroutines.flow.toList
import kotlin.time.Duration.Companion.ZERO
import kotlin.time.Duration as KDuration

/** Mirrors the legacy `genai.generateContent { }` request spec; the route is derived from its fields. */
public class GenaiSpec {
    public var apiVersion: String = "v1"
    public var project: String? = null
    public var location: String? = null
    public var model: String? = null
    public var path: String? = null
    public var temperature: Double? = null
    public var seed: Int? = null
    public var topK: Long? = null
    public var topP: Double? = null
    private var maxOutput: Long? = null
    private val system = mutableListOf<String>()
    private val user = mutableListOf<String>()

    public fun maxOutputTokens(value: Long) {
        maxOutput = value
    }

    public fun systemMessageContains(text: String) {
        system += text
    }

    public fun userMessageContains(text: String) {
        user += text
    }

    internal fun stub(genai: Genai, action: String): GenaiStub {
        val route =
            path ?: requireNotNull(model) { "model must be provided" }.let { m ->
                val p = project
                val l = location
                if (p != null && l != null) {
                    GenaiStub.vertexPath(apiVersion, p, l, m, action)
                } else {
                    "/models/$m:$action"
                }
            }
        val stub = genai.generate(route)
        temperature?.let(stub::temperature)
        topP?.let(stub::topP)
        topK?.let { stub.topK(it.toDouble()) }
        seed?.let { stub.seed(it.toLong()) }
        maxOutput?.let(stub::maxOutputTokens)
        system.forEach(stub::systemMessageContains)
        user.forEach(stub::userMessageContains)
        return stub
    }
}

public class GenaiReply {
    public var content: String = ""
    public var finishReason: String = "stop"
    public var delay: KDuration = ZERO
}

public class GenaiStreamReply {
    public var responseChunks: List<String>? = null
    /** Collected in full when the stub is registered, so it must be finite; use [delayBetweenChunks] for timing. */
    public var responseFlow: kotlinx.coroutines.flow.Flow<String>? = null
    public var finishReason: String = "stop"
    public var delay: KDuration = ZERO
    public var delayBetweenChunks: KDuration = ZERO
}

public fun Genai.generateContent(block: GenaiSpec.() -> Unit): GenaiStub =
    GenaiSpec().apply(block).stub(this, "generateContent")

public fun Genai.generateContentStream(block: GenaiSpec.() -> Unit): GenaiStub =
    GenaiSpec().apply(block).stub(this, "streamGenerateContent")

public suspend infix fun GenaiStub.responds(block: GenaiReply.() -> Unit): RegisteredStub {
    val r = GenaiReply().also { it.delay = initialDelay }.apply(block)
    return finishReason(r.finishReason).delay(r.delay).replyText(r.content)
}

public suspend infix fun GenaiStub.respondsStream(block: GenaiStreamReply.() -> Unit): RegisteredStub {
    val r =
        GenaiStreamReply().also {
            it.delay = initialDelay
            it.delayBetweenChunks = chunkDelay
        }.apply(block)
    val chunks = r.responseChunks ?: requireNotNull(r.responseFlow) { "responseChunks or responseFlow" }.toList()
    return finishReason(r.finishReason)
        .delay(r.delay)
        .delayBetweenChunks(r.delayBetweenChunks)
        .replyStream(chunks)
}
