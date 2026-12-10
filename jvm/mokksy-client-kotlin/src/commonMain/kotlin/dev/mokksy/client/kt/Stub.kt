package dev.mokksy.client.kt

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import kotlin.time.Duration

/**
 * Base fluent builder for an HTTP stub. Subclasses add provider-specific matchers and a terminal
 * `reply*` that registers it. A `jsonPath` is a JSON pointer extended with `*` and `[key=value]`
 * filters, e.g. `/messages/[role=user]/content`.
 */
@Suppress("UNCHECKED_CAST", "TooManyFunctions", "AbstractClassCanBeConcreteClass")
public abstract class Stub<S : Stub<S>> internal constructor(
    private val server: MokksyServer,
    private val path: String,
    private val method: String,
) {
    internal constructor(server: MokksyServer, path: String) : this(server, path, "POST")

    private val matchers = mutableListOf<JsonObject>()
    private val headers = mutableMapOf<String, String>()
    private var once = false
    internal var initialDelay = Duration.ZERO
        private set

    internal fun self(): S = this as S

    /** Requires the value at [jsonPath] to equal the given JSON literal, e.g. `"\"gpt-4o\""` or `"0.5"`. */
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
    ): S {
        headers[name] = value
        return self()
    }

    /** Requires the whole request body (as JSON text) to contain [text]. */
    public fun bodyContains(text: String): S = matchContains("", text)

    /** Serves a single request, then removes the stub. */
    public fun once(): S {
        once = true
        return self()
    }

    public fun delay(delay: Duration): S {
        initialDelay = delay
        return self()
    }

    /** Replies with a raw HTTP response (error simulation). */
    public suspend fun replyError(
        status: Int,
        body: String,
        contentType: String,
    ): RegisteredStub = raw(status, body, contentType, emptyMap())

    internal suspend fun raw(
        status: Int,
        body: String,
        contentType: String,
        headers: Map<String, String>,
    ): RegisteredStub {
        return send("raw") {
            put("status", status)
            put("body", body)
            put("contentType", contentType)
            putJsonObject("headers") { headers.forEach { (name, value) -> put(name, value) } }
        }
    }

    private fun match(
        jsonPath: String,
        condition: String,
        value: JsonElement,
    ): S {
        matchers +=
            buildJsonObject {
                put("path", jsonPath)
                put(condition, value)
            }
        return self()
    }

    internal suspend fun send(
        kind: String,
        fields: JsonObjectBuilder.() -> Unit,
    ): RegisteredStub {
        val stub =
            buildJsonObject {
                put("method", method)
                put("path", path)
                putJsonObject("headers") { headers.forEach { (name, value) -> put(name, value) } }
                putJsonArray("match") { matchers.forEach { add(it) } }
                put("once", once)
                putJsonObject("respond") {
                    put("kind", kind)
                    put("delayMs", initialDelay.inWholeMilliseconds)
                    fields()
                }
            }
        return RegisteredStub(server, server.register(stub.toString()))
    }
}
