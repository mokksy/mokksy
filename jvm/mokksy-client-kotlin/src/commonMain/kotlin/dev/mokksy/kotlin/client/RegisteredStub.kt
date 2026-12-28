package dev.mokksy.kotlin.client

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.time.Duration
import kotlin.time.TimeSource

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
        if (actual != times) throw mismatch(actual, times, server.unmatchedWithNote(closestStubId = id))
    }

    /**
     * Waits until this stub has served at least [times] requests.
     *
     * ```kotlin
     * stub.awaitRequests(2)
     * ```
     *
     * @throws IllegalArgumentException if [times] is negative
     * @throws AssertionError like [verify] when the timeout passes
     */
    @Suppress("InjectDispatcher") // only leaves a test dispatcher's virtual clock
    public suspend fun awaitRequests(
        times: Int,
        timeout: Duration = DEFAULT_AWAIT,
    ) {
        require(times >= 0) { "times must be non-negative, got $times" }
        require(!timeout.isNegative()) { "timeout must not be negative, got $timeout" }
        // real time even inside runTest
        withContext(Dispatchers.Default) {
            val start = TimeSource.Monotonic.markNow()
            do {
                val sentAt = start.elapsedNow()
                val actual = server.within(timeout - sentAt) { matchCount() }
                if (actual < times) {
                    if (sentAt >= timeout) throw mismatch(actual, times, stalledOrNearMisses())
                    server.pause(timeout - start.elapsedNow())
                }
            } while (actual < times)
        }
    }

    /** The near misses, or `null` if the server does not answer for them. */
    private suspend fun stalledOrNearMisses(): Pair<List<RecordedRequest>, String>? =
        try {
            server.within(Duration.ZERO) { server.unmatchedWithNote(closestStubId = id) }
        } catch (_: AssertionError) {
            null
        }

    private fun mismatch(
        actual: Int,
        times: Int,
        nearMisses: Pair<List<RecordedRequest>, String>?,
    ): AssertionError {
        val who = if (name == null) id else "$id ($name)"
        val failure = "Stub $who served $actual request(s), expected $times"
        if (nearMisses == null) return AssertionError("$failure; the unmatched requests could not be listed")
        val (closest, note) = nearMisses
        val misses = RecordedRequest.describeMisses(closest)
        val near =
            if (misses.isEmpty()) {
                "no unmatched request came close to this stub"
            } else {
                "Unmatched requests that came closest:\n$misses"
            }
        return AssertionError("$failure; $near$note")
    }

    /** Removes the stub; `false` if it is already gone, for example a consumed `once()` stub. */
    public suspend fun remove(): Boolean = server.removeStub(id)
}
