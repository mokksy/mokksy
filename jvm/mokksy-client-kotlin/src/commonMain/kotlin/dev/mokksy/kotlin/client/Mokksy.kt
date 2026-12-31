package dev.mokksy.kotlin.client

import io.ktor.client.HttpClient
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.timeout
import io.ktor.client.request.request
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlin.random.Random

private const val HEALTH_TIMEOUT_MS = 5_000L
private const val ADMIN_TIMEOUT_MS = 10_000L
private const val SCOPE_ID_RADIX = 36

/**
 * The whole server.
 *
 * ```kotlin
 * Mokksy.connect("http://127.0.0.1:4242").use { mokksy ->
 *     mokksy.withScope { scope -> scope.openai.chat() replyText "Hello" }
 * }
 * ```
 */
public class Mokksy private constructor(
    url: String,
    private val onClose: () -> Unit,
    http: HttpClient,
    private val ownsHttp: Boolean,
) : MokksyClient(url, null, http) {
    private var closed = false

    internal constructor(url: String, onClose: () -> Unit = {}) : this(
        url,
        onClose,
        HttpClient { install(HttpTimeout) { requestTimeoutMillis = ADMIN_TIMEOUT_MS } },
        ownsHttp = true,
    )

    /** The whole server through the same client; [close] leaves both running. */
    internal fun sharedView(): Mokksy = Mokksy(url, {}, http, ownsHttp = false)

    /**
     * A private view of this server: its stubs answer only requests sent to its [baseUrl], and its request log,
     * verifications and [reset] cover only those. Stubs registered on the whole server still answer in every
     * scope, after the scope's own. [close] removes what the scope holds; in suspending code prefer [withScope].
     */
    public fun scope(): MokksyScope = MokksyScope(url, Random.nextLong().toULong().toString(SCOPE_ID_RADIX), http)

    /**
     * Runs [block] with a new [Mokksy.scope] and removes the scope's stubs and requests afterwards. A stub builder of the
     * scope that was neither extended nor answered then fails a successful block with [IllegalStateException]; after
     * a failed block it is only logged.
     *
     * ```kotlin
     * mokksy.withScope { scope ->
     *     scope.openai.chat() replyText "Hello"
     *     // point the OpenAI SDK at "${scope.baseUrl()}/v1"
     *     scope.verifyNoUnexpectedRequests()
     * }
     * ```
     */
    public suspend fun <T> withScope(block: suspend (MokksyScope) -> T): T {
        val child = scope()
        val result =
            try {
                block(child)
            } catch (
                @Suppress("TooGenericExceptionCaught") failure: Throwable, // rethrown with any cleanup failure
            ) {
                try {
                    withContext(NonCancellable) { child.finish(failOnUnfinished = false) }
                } catch (
                    @Suppress("TooGenericExceptionCaught") cleanup: Throwable,
                ) {
                    failure.addSuppressed(cleanup)
                }
                throw failure
            }
        withContext(NonCancellable) { child.finish(failOnUnfinished = true) }
        return result
    }

    /** Releases the client, and stops the server if this client started it. */
    override fun close() {
        if (closed) return
        closed = true
        if (ownsHttp) http.close()
        onClose()
    }

    public companion object {
        /** Connects to a server that is already running. [close] leaves it running. */
        public suspend fun connect(baseUrl: String): Mokksy {
            // a relative URL would resolve against localhost and could hit an unrelated service
            val scheme = baseUrl.substringBefore("://", "").lowercase()
            val host = baseUrl.substringAfter("://", "").substringBefore('/').substringBefore(':')
            require(scheme in setOf("http", "https") && host.isNotBlank() && ' ' !in host) {
                "Not an absolute http(s) URL: '$baseUrl'"
            }
            val server = Mokksy(baseUrl.trimEnd('/'))
            val failure = "Cannot reach mokksy at $baseUrl"
            var connected = false
            try {
                val status =
                    try {
                        server.http
                            .request("${server.url}/__mokksy/health") {
                                timeout { requestTimeoutMillis = HEALTH_TIMEOUT_MS }
                            }.status
                    } catch (e: CancellationException) {
                        throw e
                    } catch (
                        @Suppress("TooGenericExceptionCaught") e: Exception, // engines throw unrelated types
                    ) {
                        throw IllegalStateException(failure, e)
                    }
                check(status == HttpStatusCode.OK) { "$failure: health check returned ${status.value}" }
                connected = true
                return server
            } finally {
                // also covers cancellation
                if (!connected) server.close()
            }
        }
    }
}
