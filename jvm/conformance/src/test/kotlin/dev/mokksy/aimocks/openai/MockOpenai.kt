package dev.mokksy.aimocks.openai

import dev.mokksy.aimocks.openai.model.moderation.InputType
import dev.mokksy.aimocks.shim.ShimServer
import dev.mokksy.aimocks.shim.collectBlocking
import dev.mokksy.aimocks.shim.java
import dev.mokksy.client.openai.OpenaiChatStub
import dev.mokksy.client.openai.EmbeddingsStub
import dev.mokksy.client.openai.ModerationStub
import dev.mokksy.client.openai.ResponsesStub
import kotlinx.coroutines.flow.Flow
import kotlin.time.Duration

/** Legacy `MockOpenai` facade over the Rust server. */
open class MockOpenai(
    port: Int = 0,
    verbose: Boolean = true,
) : ShimServer(port, verbose) {
    override fun baseUrl(): String = "${server.baseUrl()}/v1"

    fun completion(block: java.util.function.Consumer<ChatRequestSpec>): ChatStep =
        completion(null) { block.accept(this) }

    @Suppress("UNUSED_PARAMETER")
    @JvmSynthetic
    fun completion(name: String? = null, block: ChatRequestSpec.() -> Unit): ChatStep {
        val stub = server.openai().chat()
        ChatRequestSpec(stub).apply(block)
        return ChatStep(stub)
    }

    @Suppress("UNUSED_PARAMETER")
    fun embeddings(name: String? = null, block: EmbedRequestSpec.() -> Unit): EmbedStep {
        val stub = server.openai().embeddings()
        EmbedRequestSpec(stub).apply(block)
        return EmbedStep(stub)
    }

    @Suppress("UNUSED_PARAMETER")
    fun moderation(name: String? = null, block: ModerationRequestSpec.() -> Unit): ModerationStep {
        val stub = server.openai().moderation()
        ModerationRequestSpec(stub).apply(block)
        return ModerationStep(stub)
    }

    @Suppress("UNUSED_PARAMETER")
    fun responses(name: String? = null, block: ResponsesRequestSpec.() -> Unit): ResponsesStep {
        val stub = server.openai().responses()
        ResponsesRequestSpec(stub).apply(block)
        return ResponsesStep(stub)
    }
}

class ChatRequestSpec(private val stub: OpenaiChatStub) {
    var model: String? = null
        set(v) { field = v; v?.let(stub::model) }
    var temperature: Double? = null
        set(v) { field = v; v?.let(stub::temperature) }
    var maxTokens: Long? = null
        set(v) { field = v; v?.let(stub::maxTokens) }
    var seed: Int? = null
        set(v) { field = v; v?.let(stub::seed) }
    var topP: Double? = null
        set(v) { field = v; v?.let(stub::topP) }

    fun userMessageContains(text: String) { stub.userMessageContains(text) }

    fun systemMessageContains(text: String) { stub.systemMessageContains(text) }

    fun requestBodyContains(text: String) { stub.bodyContains(text) }

    fun model(v: String) { model = v }

    fun temperature(v: Double) { temperature = v }

    fun maxTokens(v: Long) { maxTokens = v }

    /** Typed predicates cannot cross the process boundary; only the `stream` flag is inferred, by probing. */
    fun requestMatchesPredicate(predicate: (ChatCompletionRequest) -> Boolean) {
        val ok = listOf(true, false).filter { predicate(ChatCompletionRequest(stream = it)) }
        val stream = ok.singleOrNull()
            ?: error("predicate does not constrain exactly one stream value; the shim cannot enforce it")
        stub.matchEquals("/stream", stream.toString())
    }

    @Suppress("UNUSED_PARAMETER")
    fun requestSatisfies(description: String, assertion: (ChatCompletionRequest?) -> Unit) =
        requestMatchesPredicate { req -> runCatching { assertion(req) }.isSuccess }
}

class ChatReply {
    var assistantContent: String = ""
    var finishReason: String = "stop"
    var delay: Duration = Duration.ZERO

    fun assistantContent(v: String) { assistantContent = v }

    fun finishReason(v: String) { finishReason = v }

    fun delayMillis(v: Long) { delay = kotlin.time.Duration.parse("${v}ms") }
}

class ChatStreamReply {
    var responseChunks: List<String>? = null
    var responseFlow: Flow<String>? = null
    var finishReason: String = "stop"
    var delay: Duration = Duration.ZERO
    var delayBetweenChunks: Duration = Duration.ZERO
    var sendDone: Boolean = false
}

class ErrorReply {
    var body: String = ""
    var contentType: io.ktor.http.ContentType = io.ktor.http.ContentType.Application.Json
    var delay: Duration = Duration.ZERO
    var httpStatus: io.ktor.http.HttpStatusCode = io.ktor.http.HttpStatusCode.InternalServerError
}

/** Legacy typed request, reduced to what shimmed predicates can observe. */
data class ChatCompletionRequest(val stream: Boolean = false)



class ChatStep(private val stub: OpenaiChatStub) {
    fun responds(block: java.util.function.Consumer<ChatReply>) = responds { block.accept(this) }

    fun respondsError(block: java.util.function.Consumer<ErrorReply>) =
        respondsError(String::class) { block.accept(this) }

    @JvmSynthetic
    infix fun responds(block: ChatReply.() -> Unit) {
        val r = ChatReply().apply(block)
        stub.finishReason(r.finishReason).delay(r.delay.java()).replyText(r.assistantContent)
    }

    infix fun respondsStream(block: ChatStreamReply.() -> Unit) {
        val r = ChatStreamReply().apply(block)
        val chunks =
            r.responseChunks ?: requireNotNull(r.responseFlow) { "responseChunks or responseFlow" }.collectBlocking()
        stub.finishReason(r.finishReason)
            .delay(r.delay.java())
            .delayBetweenChunks(r.delayBetweenChunks.java())
            .replyStream(chunks)
    }

    @Suppress("UNUSED_PARAMETER")
    fun respondsError(type: kotlin.reflect.KClass<*> = String::class, block: ErrorReply.() -> Unit) {
        val r = ErrorReply().apply(block)
        stub.delay(r.delay.java()).replyError(r.httpStatus.value, r.body, r.contentType.toString())
    }
}

class EmbedRequestSpec(private val stub: EmbeddingsStub) {
    var model: String? = null
        set(v) { field = v; v?.let(stub::model) }
    var user: String? = null

    fun inputContains(text: String) { stub.inputContains(text) }

    fun stringInput(text: String) { stub.inputContains(text) }

    fun stringListInput(values: List<String>) { values.forEach(stub::inputContains) }
}

class EmbedReply {
    var delay: Duration = Duration.ZERO
    internal var rows: List<List<Float>> = emptyList()

    fun embeddings(vararg vectors: List<Float>) { rows = vectors.toList() }

    fun embeddings(vectors: List<List<Float>>) { rows = vectors }
}

class EmbedStep(private val stub: EmbeddingsStub) {
    infix fun responds(block: EmbedReply.() -> Unit) {
        val r = EmbedReply().apply(block)
        stub.delay(r.delay.java()).replyEmbeddings(*r.rows.map { it.toFloatArray() }.toTypedArray())
    }

    @Suppress("UNUSED_PARAMETER")
    fun respondsError(type: kotlin.reflect.KClass<*> = String::class, block: ErrorReply.() -> Unit) {
        val r = ErrorReply().apply(block)
        stub.delay(r.delay.java()).replyError(r.httpStatus.value, r.body, r.contentType.toString())
    }
}

class ModerationRequestSpec(private val stub: ModerationStub) {
    var model: String? = null
        set(v) { field = v; v?.let(stub::model) }

    fun inputContains(text: String) { stub.inputContains(text) }
}

class ModerationReply {
    var flagged: Boolean = false
    var delay: Duration = Duration.ZERO
    internal val categories = mutableListOf<Triple<String, Double, List<InputType>>>()

    fun category(name: String, score: Double, inputTypes: List<InputType>) {
        categories += Triple(name, score, inputTypes)
    }
}

class ModerationStep(private val stub: ModerationStub) {
    infix fun responds(block: ModerationReply.() -> Unit) {
        val r = ModerationReply().apply(block)
        r.categories.forEach { (n, s, t) -> stub.category(n, s, *t.map { it.value }.toTypedArray()) }
        stub.delay(r.delay.java()).replyFlagged(r.flagged)
    }

    @Suppress("UNUSED_PARAMETER")
    fun respondsError(type: kotlin.reflect.KClass<*> = String::class, block: ErrorReply.() -> Unit) {
        val r = ErrorReply().apply(block)
        stub.delay(r.delay.java()).replyError(r.httpStatus.value, r.body, r.contentType.toString())
    }
}

class ResponsesRequestSpec(private val stub: ResponsesStub) {
    var model: String? = null
        set(v) { field = v; v?.let(stub::model) }
    var temperature: Double? = null
        set(v) { field = v; v?.let(stub::temperature) }
    var maxTokens: Long? = null
        set(v) { field = v; v?.let(stub::maxOutputTokens) }

    fun instructionsContains(text: String) { stub.instructionsContains(text) }

    fun systemMessageContains(text: String) { stub.instructionsContains(text) }

    fun userMessageContains(text: String) { stub.userMessageContains(text) }

    fun containsInputImageWithUrl(url: String) { stub.inputContains(url) }

    /** Matches the image as a URL-safe base64 data URL, like the legacy mock. */
    fun containsInputImageWithUrl(url: java.net.URL) {
        val mime = if (url.path.endsWith(".png")) "image/png" else "image/jpeg"
        stub.inputContains("data:$mime;base64," + java.util.Base64.getUrlEncoder().encodeToString(url.readBytes()))
    }

    fun containsInputFileWithNamed(name: String) { stub.inputContains(name) }

    fun containsInputFileWithId(id: String) { stub.inputContains(id) }
}

class ResponsesReply {
    var assistantContent: String = ""
    var finishReason: String? = null
    var delay: Duration = Duration.ZERO
}

class ResponsesStep(private val stub: ResponsesStub) {
    infix fun responds(block: ResponsesReply.() -> Unit) {
        val r = ResponsesReply().apply(block)
        stub.delay(r.delay.java()).replyText(r.assistantContent)
    }
}
