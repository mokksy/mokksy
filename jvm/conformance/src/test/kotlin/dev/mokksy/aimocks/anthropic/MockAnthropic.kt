package dev.mokksy.aimocks.anthropic

import dev.mokksy.aimocks.shim.ShimServer
import dev.mokksy.aimocks.shim.collectBlocking
import dev.mokksy.aimocks.shim.java
import dev.mokksy.aimocks.shim.replyRaw
import dev.mokksy.client.HttpStub
import dev.mokksy.client.Match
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
        val spec = AnthropicRequestSpec(server.anthropic().messages(), server.post("/v1/messages")).apply(block)
        return AnthropicStep(spec.stub, spec.plain)
    }
}

class AnthropicRequestSpec(internal var stub: AnthropicMessagesStub, internal var plain: HttpStub) {
    var model: String? = null
        set(v) { field = v; v?.let { match("/model", it) { model(it) } } }
    var temperature: Double? = null
        set(v) { field = v; v?.let { match("/temperature", Match.near(it)) { temperature(it) } } }
    var maxTokens: Long? = null
        set(v) { field = v; v?.let { match("/max_tokens", it) { maxOutputTokens(it) } } }
    var topP: Double? = null
        set(v) { field = v; v?.let { match("/top_p", Match.near(it)) { topP(it) } } }
    var topK: Long? = null
        set(v) { field = v; v?.let { match("/top_k", it) { topK(it) } } }
    var userId: String? = null
        set(v) { field = v; v?.let { match("/metadata/user_id", it) { userId(it) } } }

    private fun match(pointer: String, value: Any, typed: AnthropicMessagesStub.() -> AnthropicMessagesStub) {
        stub = stub.typed()
        plain = plain.body(pointer, value)
    }

    fun userMessageContains(text: String) =
        match("/messages/[role=user]/content", Match.contains(text)) { userMessageContains(text) }

    fun systemMessageContains(text: String) =
        match("/system", Match.contains(text)) { systemMessageContains(text) }

    fun requestBodyContains(text: String) {
        stub = stub.bodyContains(text)
        plain = plain.bodyContains(text)
    }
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

class AnthropicStep(private val stub: AnthropicMessagesStub, private val plain: HttpStub) {
    fun responds(block: Consumer<AnthropicReply>) = responds { block.accept(this) }

    fun respondsError(block: Consumer<AnthropicErrorReply>) = respondsError { block.accept(this) }

    @JvmSynthetic
    infix fun responds(block: AnthropicReply.() -> Unit) {
        val r = AnthropicReply().apply(block)
        stub.replyText(r.assistantContent) { reply ->
            r.messageId?.let(reply::messageId)
            reply.finishReason(r.stopReason).delay(r.delay.java())
        }
    }

    infix fun respondsStream(block: AnthropicStreamReply.() -> Unit) {
        val r = AnthropicStreamReply().apply(block)
        val chunks =
            r.responseChunks ?: requireNotNull(r.responseFlow) { "responseChunks or responseFlow" }.collectBlocking()
        stub.replyStream(chunks) { reply ->
            r.messageId?.let(reply::messageId)
            reply.finishReason(r.stopReason).delay(r.delay.java()).chunkDelay(r.delayBetweenChunks.java())
        }
    }

    @JvmSynthetic
    infix fun respondsError(block: AnthropicErrorReply.() -> Unit) {
        val r = AnthropicErrorReply().apply(block)
        plain.replyRaw(r.httpStatus, r.body, r.contentType, r.delay)
    }
}
