package dev.mokksy.aimocks.openai

import dev.mokksy.aimocks.openai.model.moderation.InputType
import dev.mokksy.aimocks.shim.ShimServer
import dev.mokksy.aimocks.shim.collectBlocking
import dev.mokksy.aimocks.shim.java
import dev.mokksy.client.openai.OpenaiChatStub
import dev.mokksy.client.openai.EmbeddingsStub
import dev.mokksy.client.openai.ModerationStub
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import java.util.function.Consumer
import kotlin.reflect.KClass
import kotlinx.coroutines.flow.Flow
import kotlin.time.Duration

/** Legacy `MockOpenai` facade over the Rust server. */
open class MockOpenai(
    port: Int = 0,
    verbose: Boolean = true,
) : ShimServer(port, verbose) {
    override fun baseUrl(): String = "${server.baseUrl()}/v1"

    fun completion(block: Consumer<ChatRequestSpec>): ChatStep =
        completion(null) { block.accept(this) }

    @Suppress("UNUSED_PARAMETER")
    @JvmSynthetic
    fun completion(name: String? = null, block: ChatRequestSpec.() -> Unit): ChatStep {
        val stub = server.openai().chat()
        return ChatStep(ChatRequestSpec(stub).apply(block).stub)
    }

    @Suppress("UNUSED_PARAMETER")
    fun embeddings(name: String? = null, block: EmbedRequestSpec.() -> Unit): EmbedStep {
        val stub = server.openai().embeddings()
        return EmbedStep(EmbedRequestSpec(stub).apply(block).stub)
    }

    @Suppress("UNUSED_PARAMETER")
    fun moderation(name: String? = null, block: ModerationRequestSpec.() -> Unit): ModerationStep {
        val stub = server.openai().moderation()
        return ModerationStep(ModerationRequestSpec(stub).apply(block).stub)
    }
}

class ChatRequestSpec(internal var stub: OpenaiChatStub) {
    var model: String? = null
        set(v) { field = v; v?.let { stub = stub.model(it) } }
    var temperature: Double? = null
        set(v) { field = v; v?.let { stub = stub.temperature(it) } }
    var maxTokens: Long? = null
        set(v) { field = v; v?.let { stub = stub.maxOutputTokens(it) } }
    var seed: Int? = null
        set(v) { field = v; v?.let { stub = stub.seed(it) } }
    var topP: Double? = null
        set(v) { field = v; v?.let { stub = stub.topP(it) } }

    fun userMessageContains(text: String) { stub = stub.userMessageContains(text) }

    fun systemMessageContains(text: String) { stub = stub.systemMessageContains(text) }

    fun requestBodyContains(text: String) { stub = stub.bodyContains(text) }

    fun model(v: String) { model = v }

    fun temperature(v: Double) { temperature = v }

    fun maxTokens(v: Long) { maxTokens = v }

    /** Typed predicates cannot cross the process boundary; only the `stream` flag is inferred, by probing. */
    fun requestMatchesPredicate(predicate: (ChatCompletionRequest) -> Boolean) {
        val ok = listOf(true, false).filter { predicate(ChatCompletionRequest(stream = it)) }
        val stream = ok.singleOrNull()
            ?: error("predicate does not constrain exactly one stream value; the shim cannot enforce it")
        stub = stub.matchEquals("/stream", stream.toString())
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

    fun delayMillis(v: Long) { delay = Duration.parse("${v}ms") }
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
    var contentType: ContentType = ContentType.Application.Json
    var delay: Duration = Duration.ZERO
    var httpStatus: HttpStatusCode = HttpStatusCode.InternalServerError
}

/** Legacy typed request, reduced to what shimmed predicates can observe. */
data class ChatCompletionRequest(val stream: Boolean = false)



class ChatStep(private val stub: OpenaiChatStub) {
    fun responds(block: Consumer<ChatReply>) = responds { block.accept(this) }

    fun respondsError(block: Consumer<ErrorReply>) =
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
    fun respondsError(type: KClass<*> = String::class, block: ErrorReply.() -> Unit) {
        val r = ErrorReply().apply(block)
        stub.delay(r.delay.java()).replyError(r.httpStatus.value, r.body, r.contentType.toString())
    }
}

class EmbedRequestSpec(internal var stub: EmbeddingsStub) {
    var model: String? = null
        set(v) { field = v; v?.let { stub = stub.model(it) } }
    var user: String? = null

    fun inputContains(text: String) { stub = stub.inputContains(text) }

    fun stringInput(text: String) { stub = stub.inputContains(text) }

    fun stringListInput(values: List<String>) { values.forEach(::inputContains) }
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
    fun respondsError(type: KClass<*> = String::class, block: ErrorReply.() -> Unit) {
        val r = ErrorReply().apply(block)
        stub.delay(r.delay.java()).replyError(r.httpStatus.value, r.body, r.contentType.toString())
    }
}

class ModerationRequestSpec(internal var stub: ModerationStub) {
    var model: String? = null
        set(v) { field = v; v?.let { stub = stub.model(it) } }

    fun inputContains(text: String) { stub = stub.inputContains(text) }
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
        val categorized = r.categories.fold(stub) { flagged, (n, s, t) ->
            flagged.category(n, s, *t.map { it.value }.toTypedArray())
        }
        categorized.delay(r.delay.java()).replyFlagged(r.flagged)
    }

    @Suppress("UNUSED_PARAMETER")
    fun respondsError(type: KClass<*> = String::class, block: ErrorReply.() -> Unit) {
        val r = ErrorReply().apply(block)
        stub.delay(r.delay.java()).replyError(r.httpStatus.value, r.body, r.contentType.toString())
    }
}
