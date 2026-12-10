package dev.mokksy.client.kt

import kotlinx.coroutines.flow.toList
import kotlin.time.Duration.Companion.ZERO
import kotlin.time.Duration as KDuration

// DSL over the stub builders: `mokksy.openai().chat().model("x") responds { text = "Hi" }`

public class Reply {
    public var text: String = ""
    public var finishReason: String? = null
    public var messageId: String? = null
    public var delay: KDuration = ZERO

    /** Legacy Anthropic names. */
    public var assistantContent: String by ::text
    public var stopReason: String? by ::finishReason
}

public class StreamReply {
    public var chunks: List<String> = emptyList()
    public var finishReason: String? = null
    public var messageId: String? = null
    /** Collected in full when the stub is registered, so it must be finite; use [delayBetweenChunks] for timing. */
    public var responseFlow: kotlinx.coroutines.flow.Flow<String>? = null
    public var delay: KDuration = ZERO
    public var delayBetweenChunks: KDuration = ZERO

    /** Legacy Anthropic names. */
    public var responseChunks: List<String> by ::chunks
    public var stopReason: String? by ::finishReason
}

public class ErrorReply {
    public var status: Int = 500
    public var body: String = ""
    public var contentType: String = "application/json"
    public var delay: KDuration = ZERO
}

public suspend infix fun ChatStub<*>.responds(block: Reply.() -> Unit): RegisteredStub {
    val r = Reply().also { it.delay = initialDelay }.apply(block)
    r.finishReason?.let(::finishReason)
    r.messageId?.let(::messageId)
    return delay(r.delay).replyText(r.text)
}

public suspend infix fun ChatStub<*>.respondsStream(block: StreamReply.() -> Unit): RegisteredStub {
    val r =
        StreamReply().also {
            it.delay = initialDelay
            it.delayBetweenChunks = chunkDelay
        }.apply(block)
    r.finishReason?.let(::finishReason)
    r.messageId?.let(::messageId)
    val chunks = r.responseFlow?.toList() ?: r.chunks
    return delay(r.delay).delayBetweenChunks(r.delayBetweenChunks).replyStream(chunks)
}

public suspend infix fun Stub<*>.respondsError(block: ErrorReply.() -> Unit): RegisteredStub {
    val r = ErrorReply().also { it.delay = initialDelay }.apply(block)
    return delay(r.delay).replyError(r.status, r.body, r.contentType)
}
