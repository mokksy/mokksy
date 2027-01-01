package dev.mokksy.kotlin.client

import kotlin.time.Duration

/**
 * A registered stub that holds its connections open, so the test can drive them.
 *
 * ```kotlin
 * val events = mokksy.sse("/events").replyLive()
 * // ... the client connects
 * events.awaitConnection(5.seconds).send("hi")
 * ```
 *
 * @param C the handle of one connection
 */
public class LiveStub<out C> internal constructor(
    private val owner: MokksyClient,
    id: String,
    name: String?,
    private val connect: (String) -> C,
) : RegisteredStub(owner, id, name) {
    /**
     * Waits until a connection this stub opened is still open and returns its handle. Each connection is returned once,
     * the oldest first, so a second call waits for the client to connect again.
     *
     * @throws IllegalArgumentException if [timeout] is negative
     * @throws IllegalStateException when the timeout passes or the server refuses
     */
    public suspend fun awaitConnection(timeout: Duration): C = connect(owner.awaitStream(id, timeout))
}
