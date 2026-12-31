package dev.mokksy.kotlin.client

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.toList
import kotlin.time.Duration.Companion.ZERO
import kotlin.time.Duration as KDuration

// DSL over the stub builders: `mokksy.openai().chat().model("x") responds { text = "Hi" }`

public class Reply {
    public var text: String = ""
    public var finishReason: String? = null
    public var messageId: String? = null
    public var delay: KDuration = ZERO
}

public class StreamReply {
    internal var explicitChunks: List<String>? = null
        private set

    public var chunks: List<String>
        get() = explicitChunks.orEmpty()
        set(value) {
            explicitChunks = value
        }

    public var finishReason: String? = null
    public var messageId: String? = null
    /** Collected in full when the stub is registered, so it must be finite; use [delayBetweenChunks] for timing. */
    public var responseFlow: Flow<String>? = null
    public var delay: KDuration = ZERO
    public var delayBetweenChunks: KDuration = ZERO
}

public class ErrorReply {
    public var status: Int = 500
    public var body: String = ""
    public var contentType: String = "application/json"
    public var delay: KDuration = ZERO
}

public suspend infix fun ChatStub<*>.responds(block: Reply.() -> Unit): RegisteredStub {
    val r = Reply().also { it.delay = initialDelay }.apply(block)
    return withOptions(r.finishReason, r.messageId).delay(r.delay).replyText(r.text)
}

public suspend infix fun ChatStub<*>.respondsStream(block: StreamReply.() -> Unit): RegisteredStub {
    val r =
        StreamReply().also {
            it.delay = initialDelay
            it.delayBetweenChunks = chunkDelay
        }.apply(block)
    val chunks = r.responseFlow?.toList() ?: r.chunks
    return withOptions(r.finishReason, r.messageId)
        .delay(r.delay)
        .delayBetweenChunks(r.delayBetweenChunks)
        .replyStream(chunks)
}

private fun ChatStub<*>.withOptions(
    finishReason: String?,
    messageId: String?,
): ChatStub<*> {
    val finished: ChatStub<*> = finishReason?.let(::finishReason) ?: this
    return messageId?.let(finished::messageId) ?: finished
}

public suspend infix fun Stub<*>.respondsError(block: ErrorReply.() -> Unit): RegisteredStub {
    val r = ErrorReply().also { it.delay = initialDelay }.apply(block)
    return delay(r.delay).replyError(r.status, r.body, r.contentType)
}
