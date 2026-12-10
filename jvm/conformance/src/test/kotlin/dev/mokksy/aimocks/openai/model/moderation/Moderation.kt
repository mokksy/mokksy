package dev.mokksy.aimocks.openai.model.moderation

/** Names as used on the wire; the shim only needs their string values. */
object ModerationCategory {
    const val HARASSMENT = "harassment"
    const val SEXUAL = "sexual"
    const val HATE = "hate"
    const val ILLICIT = "illicit"
    const val VIOLENCE = "violence"
}

enum class InputType(val value: String) {
    TEXT("text"),
    IMAGE("image"),
}
