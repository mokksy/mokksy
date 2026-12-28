package dev.mokksy.kotlin.client

/**
 * A stub on the server, returned by every `reply*` method, `responds` block, [MokksyServer.register] and
 * [MokksyServer.agentCard].
 *
 * ```kotlin
 * val weather = mokksy.openai().chat().userMessageContains("weather").replyText("Sunny")
 * // ... run the code under test
 * weather.verify(1)
 * weather.requests().single().body("/messages/0/content") shouldBe JsonPrimitive("weather in Tallinn")
 * ```
 */
public class RegisteredStub internal constructor(
    private val server: MokksyServer,
    public val id: String,
    private val name: String? = null,
) {
    /** How many requests this stub has served since the request log was last cleared. */
    public suspend fun matchCount(): Int = server.countRequestsOf(id)

    /**
     * The requests this stub served that the journal still holds, oldest first.
     *
     * @throws IllegalStateException if the server refuses
     */
    public suspend fun requests(): List<RecordedRequest> = server.requestsOf(id)

    /**
     * Checks that this stub served exactly [times] requests, including those of a consumed `once()` stub.
     *
     * ```kotlin
     * stub.verify(1)
     * ```
     *
     * @throws IllegalArgumentException if [times] is negative
     * @throws AssertionError with the expected and actual counts and the unmatched requests that came closest to
     *   this stub
     */
    public suspend fun verify(times: Int) {
        require(times >= 0) { "times must be non-negative, got $times" }
        val actual = matchCount()
        if (actual == times) return
        val (closest, note) = server.unmatchedWithNote(closestStubId = id)
        val misses = RecordedRequest.describeMisses(closest)
        val near =
            if (misses.isEmpty()) {
                "no unmatched request came close to this stub"
            } else {
                "Unmatched requests that came closest:\n$misses"
            }
        val who = if (name == null) id else "$id ($name)"
        throw AssertionError("Stub $who served $actual request(s), expected $times; $near$note")
    }

    /** Removes the stub; `false` if it is already gone, for example a consumed `once()` stub. */
    public suspend fun remove(): Boolean = server.removeStub(id)
}
