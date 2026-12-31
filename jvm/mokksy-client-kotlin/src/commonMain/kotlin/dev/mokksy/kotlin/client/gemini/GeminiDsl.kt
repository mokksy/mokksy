package dev.mokksy.kotlin.client.gemini

import dev.mokksy.kotlin.client.RegisteredStub
import dev.mokksy.kotlin.client.Reply
import dev.mokksy.kotlin.client.StreamReply
import kotlinx.coroutines.flow.toList

private const val UNSUPPORTED = "Gemini stubs do not support messageId"

/** `finishReason` is a Gemini `FinishReason`, e.g. `MAX_TOKENS`; the server sends `STOP` when unset. */
public suspend infix fun GeminiStub.responds(block: Reply.() -> Unit): RegisteredStub {
    val r = Reply().also { it.delay = initialDelay }.apply(block)
    require(r.messageId == null) { UNSUPPORTED }
    val stub = r.finishReason?.let(::finishReason) ?: this
    return stub.delay(r.delay).replyText(r.text)
}

/**
 * Supply `chunks` or `responseFlow`. Explicit `chunks`, including an empty list, take precedence.
 *
 * `finishReason` is a Gemini `FinishReason`, e.g. `MAX_TOKENS`; the server sends `STOP` when unset.
 */
public suspend infix fun GeminiStub.respondsStream(block: StreamReply.() -> Unit): RegisteredStub {
    val r =
        StreamReply().also {
            it.delay = initialDelay
            it.delayBetweenChunks = chunkDelay
        }.apply(block)
    require(r.messageId == null) { UNSUPPORTED }
    val chunks = r.explicitChunks ?: requireNotNull(r.responseFlow) { "chunks or responseFlow" }.toList()
    val stub = r.finishReason?.let(::finishReason) ?: this
    return stub.delay(r.delay).delayBetweenChunks(r.delayBetweenChunks).replyStream(chunks)
}
