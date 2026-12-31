package dev.mokksy.kotlin.client

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

private val NON_FINITE = setOf("NaN", "Infinity", "-Infinity")

/** The JSON form of a native value: a `String` is a JSON string, not JSON text. */
internal fun jsonOf(value: Any?): JsonElement =
    when (value) {
        null -> JsonNull
        is JsonPrimitive -> {
            require(value.isString || value.content !in NON_FINITE) { "JSON has no ${value.content}" }
            value
        }
        is String -> JsonPrimitive(value)
        is Boolean -> JsonPrimitive(value)
        is Number -> {
            require(value.toDouble().isFinite()) { "JSON has no $value" }
            JsonPrimitive(value)
        }
        is Map<*, *> -> JsonObject(value.entries.associate { (key, it) -> key.toString() to jsonOf(it) })
        is Iterable<*> -> JsonArray(value.map(::jsonOf))
        is Array<*> -> JsonArray(value.map(::jsonOf))
        else -> throw IllegalArgumentException("Not a JSON value: $value")
    }

/** A duration as the server takes it. */
internal fun Duration.toWireMillis(name: String): Long {
    val millis = inWholeMilliseconds
    require(isFinite() && !isNegative() && this == millis.milliseconds) {
        "$name must be a non-negative whole number of milliseconds, got $this"
    }
    return millis
}

/** Puts [name] unless the duration is zero. */
internal fun JsonObjectBuilder.putMillis(
    name: String,
    value: Duration,
) {
    val millis = value.toWireMillis(name)
    if (millis != 0L) put(name, millis)
}

internal fun JsonObjectBuilder.putStrings(
    name: String,
    values: Map<String, String>,
) {
    if (values.isNotEmpty()) putJsonObject(name) { values.forEach { (key, value) -> put(key, value) } }
}
