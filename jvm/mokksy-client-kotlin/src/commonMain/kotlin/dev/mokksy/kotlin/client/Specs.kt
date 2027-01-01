package dev.mokksy.kotlin.client

import kotlinx.serialization.json.JsonObject
import kotlin.properties.ReadWriteProperty
import kotlin.reflect.KProperty

/** Keeps the functions of an outer stub block out of a nested one. */
@DslMarker
public annotation class MokksyDsl

/** What a builder has collected so far. */
internal data class Definition(
    /** Each with the property that set it, which a later assignment replaces; `null` for a `body` condition. */
    val matchers: List<Pair<String?, JsonObject>> = emptyList(),
    val headers: Map<String, String> = emptyMap(),
    val query: Map<String, String> = emptyMap(),
    val bodyContains: List<String> = emptyList(),
    /** What the spec properties were set to, by property name, for their getters. */
    val values: Map<String, Any> = emptyMap(),
    /** A model that is part of the route rather than of the body. */
    val model: String? = null,
    val once: Boolean = false,
    val priority: Int? = null,
    val name: String? = null,
    val recordResponse: Boolean? = null,
    val replyHeaders: Map<String, String> = emptyMap(),
    val framing: StreamStub.Framing = StreamStub.Framing.RAW,
)

/**
 * The requests a stub answers, set inside its block. A JSON pointer is extended with `*`, `[key=value]` filters, `**`
 * and `{a,b}`, e.g. `/messages/[role=user]/content`.
 *
 * ```kotlin
 * mokksy.post("/orders") {
 *     header("x-tenant", "t-1")
 *     body("/customerId", 123)
 * } replyText "ok"
 * ```
 */
@MokksyDsl
public open class RequestSpec internal constructor(
    internal var definition: Definition,
) {
    /** Requires a request header with exactly this value; the name is case-insensitive. */
    public fun header(
        name: String,
        value: String,
    ) {
        definition = definition.copy(headers = definition.headers + (name to value))
    }

    /** Requires a query parameter with exactly this value. */
    public fun query(
        name: String,
        value: String,
    ) {
        definition = definition.copy(query = definition.query + (name to value))
    }

    /** Requires the raw, unescaped request body text to contain [text]; JSON escapes are not decoded. */
    public fun bodyContains(text: String) {
        definition = definition.copy(bodyContains = definition.bodyContains + text)
    }

    /**
     * Requires the body value at [pointer] to equal a native value (a `String` is a JSON string) or to meet a [Match].
     */
    public fun body(
        pointer: String,
        value: Any,
    ) {
        definition = definition.copy(matchers = definition.matchers + (null to matcher(pointer, value)))
    }

    /**
     * The condition of a property: the last value assigned wins, and `null` removes it. [value] is what the getter of
     * the property [name] reads back.
     */
    internal fun property(
        name: String,
        pointer: String,
        value: Any?,
        condition: Any? = value,
    ) {
        val kept = definition.matchers.toMutableList()
        val at = kept.indexOfFirst { it.first == pointer }
        if (at >= 0) kept.removeAt(at)
        if (condition != null) kept.add(if (at >= 0) at else kept.size, pointer to matcher(pointer, condition))
        val values = if (value == null) definition.values - name else definition.values + (name to value)
        definition = definition.copy(matchers = kept, values = values)
    }
}

/** A spec property matched at [pointer]; it reads what a prefix set, too. */
internal class Matched<T : Any>(
    private val pointer: String,
    private val condition: (T) -> Any = { it },
) : ReadWriteProperty<RequestSpec, T?> {
    @Suppress("UNCHECKED_CAST") // only setValue of the same property writes the value
    override fun getValue(
        thisRef: RequestSpec,
        property: KProperty<*>,
    ): T? = thisRef.definition.values[property.name] as T?

    override fun setValue(
        thisRef: RequestSpec,
        property: KProperty<*>,
        value: T?,
    ) {
        thisRef.property(property.name, pointer, value, value?.let(condition))
    }
}

/** A request that names a `model`. */
public open class ModelSpec internal constructor(
    definition: Definition,
) : RequestSpec(definition) {
    public open var model: String? by Matched("/model")
}

/** A request with a `model` and an `input`, such as for embeddings. */
public class InputSpec internal constructor(
    definition: Definition,
) : ModelSpec(definition) {
    public fun inputContains(text: String): Unit = body("/input", Match.contains(text))
}

/** The request fields of the sampling matchers. */
internal class SamplingPaths(
    val temperature: String,
    val topP: String,
    val maxOutputTokens: String,
)

/** A text generation request. */
public open class GenerationSpec internal constructor(
    definition: Definition,
    private val paths: SamplingPaths,
) : ModelSpec(definition) {
    public var temperature: Double? by Matched(paths.temperature) { Match.near(it) }

    public var topP: Double? by Matched(paths.topP) { Match.near(it) }

    /** The output token limit, whatever the provider calls it, e.g. `max_completion_tokens` or `num_predict`. */
    public open var maxOutputTokens: Long? by Matched(paths.maxOutputTokens)
}

internal class MessagePaths(
    val user: String,
    val system: String,
    val toolResult: String,
)

/** The matchers that the chat builders of every provider share, see [ChatApi]. */
@MokksyDsl
public sealed interface ChatMatchers {
    /** The output token limit, whatever the provider calls it. */
    public var maxOutputTokens: Long?

    public fun userMessageContains(text: String)

    public fun systemMessageContains(text: String)

    /** A tool result in the history contains [text]. */
    public fun toolResultContains(text: String)
}

/** A chat request; the matchers have the same names for every provider. */
public open class ChatSpec internal constructor(
    definition: Definition,
    paths: SamplingPaths,
    private val messages: MessagePaths,
) : GenerationSpec(definition, paths),
    ChatMatchers {
    override fun userMessageContains(text: String): Unit = body(messages.user, Match.contains(text))

    override fun systemMessageContains(text: String): Unit = body(messages.system, Match.contains(text))

    override fun toolResultContains(text: String): Unit = body(messages.toolResult, Match.contains(text))
}
