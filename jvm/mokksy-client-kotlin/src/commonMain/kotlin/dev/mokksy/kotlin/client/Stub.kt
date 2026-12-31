package dev.mokksy.kotlin.client

import io.ktor.http.HttpStatusCode
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import kotlin.time.Duration

/**
 * Base fluent builder for an HTTP stub. Subclasses add provider-specific matchers and a terminal
 * `reply*` that registers it. A `jsonPath` is a JSON pointer extended with `*`, `[key=value]`,
 * `**`, `{a,b}`
 * filters, e.g. `/messages/[role=user]/content`.
 *
 * Builders are immutable: every function that returns the builder returns a changed copy, so one can be reused:
 *
 * ```kotlin
 * val chat = mokksy.openai().chat().model("gpt-6-luna")
 * chat.once().replyError(429, "{}", "application/json")
 * chat.replyText("Hi") // not once
 * ```
 */
@Suppress("UNCHECKED_CAST", "TooManyFunctions", "AbstractClassCanBeConcreteClass")
public abstract class Stub<S : Stub<S>> internal constructor(
    internal val server: MokksyServer,
    internal val path: String,
    internal val method: String,
) {
    internal constructor(server: MokksyServer, path: String) : this(server, path, "POST")

    internal var definition = Definition()
        private set

    internal val initialDelay: Duration get() = definition.delay
    internal val chunkDelay: Duration get() = definition.chunkDelay

    /** Route suffix and match priority of [replyError]; builders whose error shares a route with replies raise them. */
    internal var errorPathSuffix = ""
    internal var errorPriority = 0
    internal var errorMatch: List<JsonObject> = emptyList()

    internal fun self(): S = this as S

    /** A new builder of the same class and route, with an empty [definition]. */
    internal abstract fun newInstance(): Stub<S>

    /** A copy of this builder with a changed [definition]; this one stays as it is. */
    internal fun derive(change: Definition.() -> Definition): S {
        val next: Stub<S> = newInstance()
        next.definition = definition.change()
        return next.self()
    }

    /** Requires the value at [jsonPath] to equal the given JSON literal, e.g. `"\"gpt-6-luna\""` or `"0.5"`. */
    public fun matchEquals(
        jsonPath: String,
        jsonLiteral: String,
    ): S = match(jsonPath, "equals", Json.parseToJsonElement(jsonLiteral))

    /** Requires the number at [jsonPath] to be within 1e-6 of [value] (clients that send 32-bit floats). */
    public fun matchNear(
        jsonPath: String,
        value: Double,
    ): S = match(jsonPath, "near", JsonPrimitive(value))

    /** Requires the (stringified) value at [jsonPath] to contain [text]. */
    public fun matchContains(
        jsonPath: String,
        text: String,
    ): S = match(jsonPath, "contains", JsonPrimitive(text))

    internal fun matchValue(
        jsonPath: String,
        value: String,
    ): S = match(jsonPath, "equals", JsonPrimitive(value))

    internal fun matchValue(
        jsonPath: String,
        value: Number,
    ): S = match(jsonPath, "equals", JsonPrimitive(value))

    /**
     * Requires a request header with exactly this value; the name is case-insensitive.
     *
     * ```kotlin
     * mokksy.openai().chat().header("authorization", "Bearer team-a").replyText("Hi")
     * ```
     */
    public fun header(
        name: String,
        value: String,
    ): S = derive { copy(headers = headers + (name to value)) }

    /** Requires the raw, unescaped request body text to contain [text]; JSON escapes such as `\n` are not decoded. */
    public fun bodyContains(text: String): S = derive { copy(bodyContains = bodyContains + text) }

    /** Serves a single request, then removes the stub. */
    public fun once(): S = derive { copy(once = true) }

    /**
     * Whether the journal keeps the bodies of replies to this stub, and records each frame of a streamed one;
     * overrides the server's `MOKKSY_JOURNAL_RESPONSES`.
     *
     * ```kotlin
     * mokksy.stub(HttpStub.Method.GET, "/weather").recordResponse(true).reply("sunny")
     * mokksy.awaitEvent(EventQuery.response().path("/weather")).body() // JsonPrimitive("sunny")
     * ```
     */
    public fun recordResponse(recordResponse: Boolean): S = derive { copy(recordResponse = recordResponse) }

    public fun delay(delay: Duration): S = derive { copy(delay = delay) }

    /** Replies with a raw HTTP response (error simulation). */
    public open suspend fun replyError(
        status: Int,
        body: String,
        contentType: String,
    ): RegisteredStub = raw(status, body, contentType, emptyMap(), errorPathSuffix, errorPriority, errorMatch)

    @Suppress("LongParameterList")
    internal suspend fun raw(
        status: Int,
        body: String,
        contentType: String,
        headers: Map<String, String>,
        pathSuffix: String = "",
        priority: Int = 0,
        extraMatch: List<JsonObject> = emptyList(),
    ): RegisteredStub {
        return send("raw", pathSuffix, priority, extraMatch) {
            if (status != HttpStatusCode.OK.value) put("status", status)
            put("body", body)
            if (contentType != "application/json") put("contentType", contentType)
            putHeaders(headers)
        }
    }

    /** Puts `headers` unless there are none. */
    internal fun JsonObjectBuilder.putHeaders(headers: Map<String, String>) {
        if (headers.isNotEmpty()) putJsonObject("headers") { headers.forEach { (name, value) -> put(name, value) } }
    }

    private fun match(
        jsonPath: String,
        condition: String,
        value: JsonElement,
    ): S = derive { copy(matchers = matchers + matcher(jsonPath, condition, value)) }

    /** Puts `chunkDelayMs` unless it is zero. */
    internal fun JsonObjectBuilder.putChunkDelay(chunkDelay: Duration) {
        if (chunkDelay.inWholeMilliseconds != 0L) put("chunkDelayMs", chunkDelay.inWholeMilliseconds)
    }

    /** Backs [ChatApi.toolCall]. */
    internal fun addToolCall(
        name: String,
        arguments: String,
        id: String?,
    ): S {
        val call =
            buildJsonObject {
                put("name", name)
                put("arguments", Json.parseToJsonElement(arguments))
                id?.let { put("id", it) }
            }
        return derive { copy(toolCalls = toolCalls + call) }
    }

    internal fun JsonObjectBuilder.putToolCalls() {
        if (definition.toolCalls.isNotEmpty()) put("toolCalls", JsonArray(definition.toolCalls))
    }

    internal fun requireToolCalls() {
        check(definition.toolCalls.isNotEmpty()) { "call toolCall(...) before replyToolCalls()" }
    }

    internal suspend fun send(
        kind: String,
        pathSuffix: String = "",
        priority: Int = 0,
        extraMatch: List<JsonObject> = emptyList(),
        fields: JsonObjectBuilder.() -> Unit,
    ): RegisteredStub {
        val stub =
            buildJsonObject {
                put("method", method)
                // A suffix that is a group, such as `:(a|b)`, is a regular expression; the path
                // before it is matched literally.
                if (pathSuffix.startsWith(":(")) {
                    put("path", path.replace(regexMetacharacters) { "\\" + it.value } + pathSuffix)
                    put("pathIsRegex", true)
                } else {
                    put("path", path + pathSuffix)
                }
                with(definition) {
                    if (headers.isNotEmpty()) {
                        putJsonObject("headers") { headers.forEach { (name, value) -> put(name, value) } }
                    }
                    if (bodyContains.isNotEmpty()) putJsonArray("bodyContains") { bodyContains.forEach { add(it) } }
                    if (matchers.isNotEmpty() || extraMatch.isNotEmpty()) {
                        putJsonArray("match") { (matchers + extraMatch).forEach { add(it) } }
                    }
                    if (once) put("once", true)
                    recordResponse?.let { put("recordResponse", it) }
                }
                if (priority != 0) put("priority", priority)
                putJsonObject("respond") {
                    put("kind", kind)
                    if (initialDelay.inWholeMilliseconds != 0L) put("delayMs", initialDelay.inWholeMilliseconds)
                    fields()
                }
            }
        return server.register(stub.toString())
    }
}

/** What a builder has collected so far; [chunkDelay] and the reply options apply to some builders only. */
internal data class Definition(
    val matchers: List<JsonObject> = emptyList(),
    val headers: Map<String, String> = emptyMap(),
    val bodyContains: List<String> = emptyList(),
    val once: Boolean = false,
    val recordResponse: Boolean? = null,
    val delay: Duration = Duration.ZERO,
    val chunkDelay: Duration = Duration.ZERO,
    val toolCalls: List<JsonObject> = emptyList(),
    val finishReason: String? = null,
    val messageId: String? = null,
    val modelVersion: String? = null,
    val parts: List<JsonElement> = emptyList(),
    val safetyRatings: List<JsonObject> = emptyList(),
    val usage: JsonObject? = null,
    val categories: List<JsonObject> = emptyList(),
    val openSteps: List<JsonObject> = emptyList(),
    val replyHeaders: Map<String, String> = emptyMap(),
    val responseId: String? = null,
    val bareEvents: Boolean = false,
    val framing: StreamStub.Framing = StreamStub.Framing.SSE,
)

// `Regex.escape` quotes with `\Q..\E`, which the server's regex syntax lacks
private val regexMetacharacters = Regex("""[.*+?^${'$'}{}()|\[\]\\]""")

internal fun matcher(
    jsonPath: String,
    condition: String,
    value: JsonElement,
): JsonObject =
    buildJsonObject {
        put("path", jsonPath)
        put(condition, value)
    }
