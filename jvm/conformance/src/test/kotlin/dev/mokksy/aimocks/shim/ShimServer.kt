package dev.mokksy.aimocks.shim

import dev.mokksy.client.HttpStub
import dev.mokksy.client.Mokksy
import java.net.URI
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlin.time.Duration
import kotlin.time.toJavaDuration

/** One Rust `mokksy` process behind each legacy `Mock*` facade. */
@Suppress("UnusedParameter")
abstract class ShimServer(port: Int = 0, verbose: Boolean = true) {
    val server: Mokksy =
        Mokksy.start().also { s ->
            Runtime.getRuntime().addShutdownHook(Thread { s.close() })
        }

    open fun baseUrl(): String = server.baseUrl()

    fun port(): Int = URI.create(server.baseUrl()).port

    fun verifyNoUnexpectedRequests() = server.verifyNoUnexpectedRequests()

    fun shutdown() = server.close()
}

internal fun Flow<String>.collectBlocking(): List<String> = runBlocking { toList() }

internal fun Duration.java() = toJavaDuration()

/**
 * A custom error body has no provider verb, so it goes to the plain route, which mirrors the matchers.
 * The always-true method condition keeps it as specific as a reply with a stream condition.
 */
internal fun HttpStub.replyRaw(status: Int, body: String, contentType: String, delay: Duration) {
    body("method", "POST").priority(1).reply {
        it.status(status).body(body).header("content-type", contentType).delay(delay.java())
    }
}
