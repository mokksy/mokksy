package dev.mokksy.kotlin.client

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/** What one reply adds to the request side of its stub; a `null` path keeps the builder's. */
internal class Route(
    val path: String? = null,
    val isRegex: Boolean = false,
    val match: List<JsonObject> = emptyList(),
)

private const val FIRST_ERROR_STATUS = 400
private const val LAST_ERROR_STATUS = 599

/**
 * A stub under construction: what it matches, how it is served and, with a `reply*` function, what it answers.
 * Invoking a builder with a block returns one that matches more.
 *
 * Builders are immutable: every function that returns a builder returns a changed copy, so one can be reused:
 *
 * ```kotlin
 * val chat = mokksy.openai.chat { model = "gpt-6-luna" }
 * chat.once().replyError(429) { message = "Slow down" }
 * chat { userMessageContains("hi") } replyText "Hi"
 * ```
 */
public abstract class Stub<S : Stub<S, M>, M : RequestSpec> internal constructor(
    internal val client: MokksyClient,
    internal val path: String,
    internal val method: String?,
) {
    internal var definition: Definition = Definition()
        private set

    init {
        client.track(this)
    }

    /** A new builder of the same class and route, with an empty [definition]. */
    internal abstract fun newInstance(): S

    internal abstract fun spec(definition: Definition): M

    /** A copy of this builder with a changed [definition]; this one stays as it is. */
    internal fun derive(change: (Definition) -> Definition): S {
        val changed = change(definition)
        client.untrack(this)
        val next = newInstance()
        (next as Stub<*, *>).definition = changed
        return next
    }

    /** Takes over the matchers and policy of [source], a builder of another kind, which counts as extended. */
    internal fun extend(source: Stub<*, *>) {
        definition = source.definition
        source.client.untrack(source)
    }

    /** A copy that also matches what [block] sets. */
    public operator fun invoke(block: M.() -> Unit): S = derive { spec(it).apply(block).definition }

    /** Serves a single request, then removes the stub. */
    public fun once(): S = derive { it.copy(once = true) }

    /** Breaks ties between equally specific stubs; higher wins. An error reply has priority 1 unless set. */
    public fun priority(priority: Int): S = derive { it.copy(priority = priority) }

    /** A label, unique among the stubs of its scope, used in failure messages. */
    public fun named(name: String): S = derive { it.copy(name = name) }

    /**
     * Whether the journal keeps the bodies of replies to this stub, and records each frame of a streamed one;
     * overrides the server's `MOKKSY_JOURNAL_RESPONSES`.
     *
     * ```kotlin
     * mokksy.get("/weather").recordResponse(true) replyText "sunny"
     * mokksy.awaitEvent(EventQuery.response().path("/weather")).body() // JsonPrimitive("sunny")
     * ```
     */
    public fun recordResponse(recordResponse: Boolean): S = derive { it.copy(recordResponse = recordResponse) }

    /** Registers the stub with a reply of [kind]; every `reply*` function ends here. */
    internal suspend fun answer(
        kind: String,
        options: ReplyOptions,
        route: Route = Route(),
        errorPriority: Int = 0,
        fields: JsonObjectBuilder.() -> Unit = {},
    ): RegisteredStub {
        val stub =
            buildJsonObject {
                method?.let { put("method", it) }
                put("path", route.path ?: path)
                if (route.isRegex) put("pathIsRegex", true)
                with(definition) {
                    name?.let { put("name", it) }
                    putStrings("headers", headers)
                    putStrings("query", query)
                    if (bodyContains.isNotEmpty()) putJsonArray("bodyContains") { bodyContains.forEach { add(it) } }
                    val match = matchers.map { it.second } + route.match
                    if (match.isNotEmpty()) put("match", JsonArray(match))
                    if (once) put("once", true)
                    recordResponse?.let { put("recordResponse", it) }
                    (priority ?: errorPriority).takeIf { it != 0 }?.let { put("priority", it) }
                }
                putJsonObject("reply") {
                    put("kind", kind)
                    putMillis("delayMs", options.delay)
                    options.writeTo(this)
                    fields()
                    putStrings("headers", definition.replyHeaders + options.headers)
                }
            }.toString()
        // a reply the client rejects, above or earlier, leaves the builder unfinished
        client.untrack(this)
        return client.register(stub)
    }

    /**
     * As [answer], for an error: priority 1 wins against an equally specific reply. Where the replies carry a `stream`
     * condition, [offset] adds an always-true one, as specificity is compared before priority.
     */
    @Suppress("LongParameterList")
    internal suspend fun answerError(
        kind: String,
        status: Int,
        options: ReplyOptions,
        route: Route = Route(),
        offset: Boolean = false,
        fields: JsonObjectBuilder.() -> Unit,
    ): RegisteredStub {
        require(status in FIRST_ERROR_STATUS..LAST_ERROR_STATUS) { "Expected an error status from 400 to 599" }
        val always = if (offset) listOf(matcher("method", JsonPrimitive(method))) else emptyList()
        return answer(kind, options, Route(route.path, route.isRegex, route.match + always), 1, fields)
    }
}

/** As [Stub.answer], for a reply whose connections the test drives. */
internal suspend fun <C> Stub<*, *>.answerLive(
    kind: String,
    options: ReplyOptions,
    connect: (String) -> C,
    fields: JsonObjectBuilder.() -> Unit = {},
): LiveStub<C> {
    val stub = answer(kind, options, fields = fields)
    return LiveStub(client, stub.id, definition.name, connect)
}

/** A stub of a provider's endpoint; [replyError] sends that provider's error body. */
public abstract class ProviderStub<S : ProviderStub<S, M, E>, M : RequestSpec, E : ErrorReply> internal constructor(
    client: MokksyClient,
    path: String,
    internal val provider: String,
) : Stub<S, M>(client, path, "POST") {
    internal abstract fun errorReply(): E

    internal open fun errorRoute(): Route = Route()

    internal open val errorOffset: Boolean get() = false

    /**
     * The provider's error body with this status; answers every request this stub matches.
     *
     * ```kotlin
     * mokksy.openai.chat().replyError(429) { message = "Slow down" }
     * ```
     */
    public suspend fun replyError(
        status: Int,
        block: E.() -> Unit,
    ): RegisteredStub {
        val reply = errorReply().apply(block)
        val message = requireNotNull(reply.message) { "replyError needs a message" }
        return answerError("$provider.error", status, reply, errorRoute(), errorOffset) {
            put("status", status)
            put("message", message)
        }
    }
}

/** An embeddings endpoint of OpenAI's shape. */
public abstract class EmbedStub<S : EmbedStub<S, E>, E : ErrorReply> internal constructor(
    client: MokksyClient,
    path: String,
    provider: String,
    private val kind: String,
) : ProviderStub<S, InputSpec, E>(client, path, provider) {
    override fun spec(definition: Definition): InputSpec = InputSpec(definition)

    /** Replies with these vectors in order. */
    public suspend fun replyEmbeddings(vararg vectors: FloatArray): RegisteredStub = replyEmbeddings(*vectors) {}

    /** As [replyEmbeddings], with options. */
    public suspend fun replyEmbeddings(
        vararg vectors: FloatArray,
        block: ReplyOptions.() -> Unit,
    ): RegisteredStub {
        val embeddings = embeddings(vectors)
        return answer(kind, ReplyOptions().apply(block)) { put("embeddings", embeddings) }
    }
}

internal fun embeddings(vectors: Array<out FloatArray>): JsonArray {
    require(vectors.isNotEmpty()) { "Reply needs at least one vector" }
    return JsonArray(
        vectors.map { row ->
            require(row.all { it.isFinite() }) { "JSON has no non-finite numbers" }
            JsonArray(row.map { JsonPrimitive(it) })
        },
    )
}
