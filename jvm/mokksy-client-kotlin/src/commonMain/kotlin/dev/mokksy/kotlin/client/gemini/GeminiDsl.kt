package dev.mokksy.kotlin.client.gemini

import dev.mokksy.kotlin.client.RegisteredStub
import kotlinx.coroutines.flow.toList
import kotlin.time.Duration.Companion.ZERO
import kotlin.time.Duration as KDuration

public class GeminiReply {
    public var content: String = ""
    /** Gemini `FinishReason`, e.g. `MAX_TOKENS`; the server sends `STOP` when unset. */
    public var finishReason: String? = null
    public var delay: KDuration = ZERO
}

public class GeminiStreamReply {
    public var responseChunks: List<String>? = null
    /** Collected in full when the stub is registered, so it must be finite; use [delayBetweenChunks] for timing. */
    public var responseFlow: kotlinx.coroutines.flow.Flow<String>? = null
    /** Gemini `FinishReason`, e.g. `MAX_TOKENS`; the server sends `STOP` when unset. */
    public var finishReason: String? = null
    public var delay: KDuration = ZERO
    public var delayBetweenChunks: KDuration = ZERO
}

public suspend infix fun GeminiStub.responds(block: GeminiReply.() -> Unit): RegisteredStub {
    val r = GeminiReply().also { it.delay = initialDelay }.apply(block)
    r.finishReason?.let { finishReason(it) }
    return delay(r.delay).replyText(r.content)
}

public suspend infix fun GeminiStub.respondsStream(block: GeminiStreamReply.() -> Unit): RegisteredStub {
    val r =
        GeminiStreamReply().also {
            it.delay = initialDelay
            it.delayBetweenChunks = chunkDelay
        }.apply(block)
    val chunks = r.responseChunks ?: requireNotNull(r.responseFlow) { "responseChunks or responseFlow" }.toList()
    r.finishReason?.let { finishReason(it) }
    return delay(r.delay)
        .delayBetweenChunks(r.delayBetweenChunks)
        .replyStream(chunks)
}
