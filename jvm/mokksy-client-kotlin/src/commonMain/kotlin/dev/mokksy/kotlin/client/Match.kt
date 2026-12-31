package dev.mokksy.kotlin.client

import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

private const val DEFAULT_EPSILON = 1e-6

/**
 * A condition on a body value other than equality, for `body(pointer, match)`:
 *
 * ```kotlin
 * mokksy.post("/orders") {
 *     body("/note", Match.contains("urgent"))
 *     body("/total", Match.near(9.99))
 * } replyText "ok"
 * ```
 */
public class Match private constructor(
    private val condition: String,
    private val value: JsonPrimitive,
    private val epsilon: Double?,
) {
    internal fun toJson(pointer: String): JsonObject =
        buildJsonObject {
            put("path", pointer)
            put(condition, value)
            epsilon?.let { put("epsilon", it) }
        }

    public companion object {
        /** The value, or any value inside it, contains [text]. */
        public fun contains(text: String): Match = Match("contains", JsonPrimitive(text), null)

        /** The whole string value matches the regular expression. */
        public fun matches(regex: String): Match = Match("matches", JsonPrimitive(regex), null)

        /** The number is within `1e-6` of [x], tolerating float rounding such as `0.7` sent as a 32-bit float. */
        public fun near(x: Double): Match = near(x, DEFAULT_EPSILON)

        /** The number is within [epsilon] of [x]. */
        public fun near(
            x: Double,
            epsilon: Double,
        ): Match {
            require(x.isFinite() && epsilon.isFinite() && epsilon >= 0) {
                "near needs a finite number and epsilon >= 0"
            }
            return Match("near", JsonPrimitive(x), epsilon.takeUnless { it == DEFAULT_EPSILON })
        }
    }
}

/** The wire matcher of `body(pointer, expected)`: a plain value means equals. */
internal fun matcher(
    pointer: String,
    expected: Any,
): JsonObject {
    if (expected is Match) return expected.toJson(pointer)
    val value = jsonOf(expected)
    require(value != JsonNull) { "JSON null cannot be matched: body(\"$pointer\", null)" }
    return buildJsonObject {
        put("path", pointer)
        put("equals", value)
    }
}
