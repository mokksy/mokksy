package dev.mokksy.aimocks.anthropic

import dev.mokksy.aimocks.shim.ShimServer
import dev.mokksy.aimocks.shim.collectBlocking
import dev.mokksy.aimocks.shim.java
import dev.mokksy.client.anthropic.AnthropicMessagesStub
import kotlinx.coroutines.flow.Flow
import java.util.function.Consumer
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

/** Legacy `MockAnthropic` facade over the Rust server. */
open class MockAnthropic(
    port: Int = 0,
    verbose: Boolean = true,
) : ShimServer(port, verbose) {
    fun messages(block: Consumer<AnthropicRequestSpec>): AnthropicStep = messages(null) { block.accept(this) }

    @Suppress("UNUSED_PARAMETER")
    @JvmSynthetic
    fun messages(name: String? = null, block: AnthropicRequestSpec.() -> Unit): AnthropicStep {
        val stub = server.anthropic().messages()
        return AnthropicStep(AnthropicRequestSpec(stub).apply(block).stub)
    }
}

class AnthropicRequestSpec(internal var stub: AnthropicMessagesStub) {
    var model: String? = null
        set(v) { field = v; v?.let { stub = stub.model(it) } }
    var temperature: Double? = null
        set(v) { field = v; v?.let { stub = stub.temperature(it) } }
    var maxTokens: Long? = null
        set(v) { field = v; v?.let { stub = stub.maxOutputTokens(it) } }
    var topP: Double? = null
        set(v) { field = v; v?.let { stub = stub.topP(it) } }
    var topK: Long? = null
        set(v) { field = v; v?.let { stub = stub.topK(it) } }
    var userId: String? = null
        set(v) { field = v; v?.let { stub = stub.userId(it) } }

    fun userMessageContains(text: String) { stub = stub.userMessageContains(text) }

    fun systemMessageContains(text: String) { stub = stub.systemMessageContains(text) }

    fun requestBodyContains(text: String) { stub = stub.bodyContains(text) }
}

class AnthropicReply {
    var messageId: String? = null
    var assistantContent: String = ""
    var stopReason: String = "end_turn"
    var delay: Duration = Duration.ZERO

    fun assistantContent(v: String) { assistantContent = v }

    fun delayMillis(v: Long) { delay = v.milliseconds }
}

class AnthropicStreamReply {
    var messageId: String? = null
    var responseChunks: List<String>? = null
    var responseFlow: Flow<String>? = null
    var stopReason: String = "end_turn"
    var delay: Duration = Duration.ZERO
    var delayBetweenChunks: Duration = Duration.ZERO
}

class AnthropicErrorReply {
    var body: String = ""
    var contentType: String = "application/json"
    var httpStatus: Int = 500
    var delay: Duration = Duration.ZERO

    fun status(code: Int) { httpStatus = code }
}

class AnthropicStep(private val stub: AnthropicMessagesStub) {
    fun responds(block: Consumer<AnthropicReply>) = responds { block.accept(this) }

    fun respondsError(block: Consumer<AnthropicErrorReply>) = respondsError { block.accept(this) }

    @JvmSynthetic
    infix fun responds(block: AnthropicReply.() -> Unit) {
        val r = AnthropicReply().apply(block)
        val named = r.messageId?.let(stub::messageId) ?: stub
        named.finishReason(r.stopReason).delay(r.delay.java()).replyText(r.assistantContent)
    }

    infix fun respondsStream(block: AnthropicStreamReply.() -> Unit) {
        val r = AnthropicStreamReply().apply(block)
        val named = r.messageId?.let(stub::messageId) ?: stub
        val chunks =
            r.responseChunks ?: requireNotNull(r.responseFlow) { "responseChunks or responseFlow" }.collectBlocking()
        named.finishReason(r.stopReason)
            .delay(r.delay.java())
            .delayBetweenChunks(r.delayBetweenChunks.java())
            .replyStream(chunks)
    }

    @JvmSynthetic
    infix fun respondsError(block: AnthropicErrorReply.() -> Unit) {
        val r = AnthropicErrorReply().apply(block)
        stub.delay(r.delay.java()).replyError(r.httpStatus, r.body, r.contentType)
    }
}
