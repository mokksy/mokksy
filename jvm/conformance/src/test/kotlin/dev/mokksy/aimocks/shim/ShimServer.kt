package dev.mokksy.aimocks.shim

import dev.mokksy.client.MokksyServer
import java.net.URI
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlin.time.Duration
import kotlin.time.toJavaDuration

/** One Rust `mokksy` process behind each legacy `Mock*` facade. */
@Suppress("UnusedParameter")
abstract class ShimServer(port: Int = 0, verbose: Boolean = true) {
    val server: MokksyServer =
        MokksyServer.start().also { s ->
            Runtime.getRuntime().addShutdownHook(Thread { s.close() })
        }

    open fun baseUrl(): String = server.baseUrl()

    fun port(): Int = URI.create(server.baseUrl()).port

    fun verifyNoUnexpectedRequests() = server.verifyNoUnexpectedRequests()

    fun shutdown() = server.close()
}

internal fun Flow<String>.collectBlocking(): List<String> = runBlocking { toList() }

internal fun Duration.java() = toJavaDuration()
