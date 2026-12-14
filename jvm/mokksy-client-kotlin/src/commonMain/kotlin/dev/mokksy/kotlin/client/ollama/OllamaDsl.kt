package dev.mokksy.kotlin.client.ollama

import dev.mokksy.kotlin.client.RegisteredStub
import dev.mokksy.kotlin.client.Reply
import dev.mokksy.kotlin.client.StreamReply
import kotlinx.coroutines.flow.toList

private const val UNSUPPORTED = "Ollama stubs support neither finishReason nor messageId"

public suspend infix fun OllamaStub<*>.responds(block: Reply.() -> Unit): RegisteredStub {
    val r = Reply().also { it.delay = initialDelay }.apply(block)
    require(r.finishReason == null && r.messageId == null) { UNSUPPORTED }
    return delay(r.delay).replyText(r.text)
}

public suspend infix fun OllamaStub<*>.respondsStream(block: StreamReply.() -> Unit): RegisteredStub {
    val r =
        StreamReply().also {
            it.delay = initialDelay
            it.delayBetweenChunks = chunkDelay
        }.apply(block)
    require(r.finishReason == null && r.messageId == null) { UNSUPPORTED }
    val chunks = r.responseFlow?.toList() ?: r.chunks
    return delay(r.delay).delayBetweenChunks(r.delayBetweenChunks).replyStream(chunks)
}
