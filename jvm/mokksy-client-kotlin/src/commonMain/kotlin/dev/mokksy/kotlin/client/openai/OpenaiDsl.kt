package dev.mokksy.kotlin.client.openai

import dev.mokksy.kotlin.client.RegisteredStub
import kotlin.time.Duration.Companion.ZERO
import kotlin.time.Duration as KDuration

public class EmbeddingsReply {
    public var delay: KDuration = ZERO
    internal var rows: List<FloatArray> = emptyList()

    public fun embeddings(vararg vectors: List<Float>) {
        rows = vectors.map { it.toFloatArray() }
    }
}

@Suppress("SpreadOperator")
public suspend infix fun EmbeddingsStub.responds(block: EmbeddingsReply.() -> Unit): RegisteredStub {
    val r = EmbeddingsReply().also { it.delay = initialDelay }.apply(block)
    return delay(r.delay).replyEmbeddings(*r.rows.toTypedArray())
}

public class ModerationReply {
    public var flagged: Boolean = false
    public var delay: KDuration = ZERO
    internal val categories = mutableListOf<Triple<String, Double, List<String>>>()

    public fun category(name: String, score: Double, inputTypes: List<String>) {
        categories += Triple(name, score, inputTypes)
    }
}

@Suppress("SpreadOperator")
public suspend infix fun ModerationStub.responds(block: ModerationReply.() -> Unit): RegisteredStub {
    val r = ModerationReply().also { it.delay = initialDelay }.apply(block)
    r.categories.forEach { (n, s, t) -> category(n, s, *t.toTypedArray()) }
    return delay(r.delay).replyFlagged(r.flagged)
}

public class ResponsesSpec internal constructor(internal val stub: ResponsesStub) {
    public var model: String? = null
    public var temperature: Double? = null
    public var maxTokens: Long? = null

    // applied once, after the block, so that the last assignment wins
    internal fun applyProperties() {
        model?.let(stub::model)
        temperature?.let(stub::temperature)
        maxTokens?.let(stub::maxOutputTokens)
    }

    public fun instructionsContains(text: String): ResponsesStub = stub.instructionsContains(text)

    public fun systemMessageContains(text: String): ResponsesStub = stub.instructionsContains(text)

    public fun userMessageContains(text: String): ResponsesStub = stub.userMessageContains(text)

    public fun containsInputImageWithUrl(url: String): ResponsesStub = stub.inputContains(url)

    public fun containsInputFileWithNamed(name: String): ResponsesStub = stub.inputContains(name)

    public fun containsInputFileWithId(id: String): ResponsesStub = stub.inputContains(id)
}

public class ResponsesReply {
    public var assistantContent: String = ""
    public var delay: KDuration = ZERO
}

public fun OpenAi.responses(block: ResponsesSpec.() -> Unit): ResponsesStub =
    responses().also { ResponsesSpec(it).apply(block).applyProperties() }

public suspend infix fun ResponsesStub.responds(block: ResponsesReply.() -> Unit): RegisteredStub {
    val r = ResponsesReply().also { it.delay = initialDelay }.apply(block)
    return delay(r.delay).replyText(r.assistantContent)
}
