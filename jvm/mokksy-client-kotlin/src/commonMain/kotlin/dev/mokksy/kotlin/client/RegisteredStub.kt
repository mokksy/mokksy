package dev.mokksy.kotlin.client

/**
 * A stub on the server, returned by every `reply*` method and `responds` block.
 *
 * ```kotlin
 * val weather = mokksy.openai().chat().userMessageContains("weather").replyText("Sunny")
 * // ... run the code under test
 * weather.matchCount() shouldBe 1
 * ```
 */
public class RegisteredStub internal constructor(
    private val server: MokksyServer,
    public val id: String,
) {
    /** How many requests this stub has served since the request log was last cleared. */
    public suspend fun matchCount(): Int = server.countRequestsOf(id)

    /** The requests this stub served, as a JSON array of `{method, path, headers, query, body}`. */
    public suspend fun requests(): String = server.requestsOf(id)

    /** Removes the stub; `false` if it is already gone, for example a consumed `once()` stub. */
    public suspend fun remove(): Boolean = server.removeStub(id)
}
