package dev.mokksy.client.kt.ollama

import dev.mokksy.client.kt.RegisteredStub
import dev.mokksy.client.kt.Reply
import dev.mokksy.client.kt.StreamReply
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
