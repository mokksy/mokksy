package dev.mokksy.kotlin.client

import dev.mokksy.server.ServerBinary
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Starts a local server on an ephemeral port; [Mokksy.close] stops it. The binary is the one
 * [ServerBinary.path] finds, so `mokksy` needs no installation.
 *
 * ```kotlin
 * Mokksy.start().use { mokksy -> /* ... */ }
 * ```
 */
public fun Mokksy.Companion.start(): Mokksy = start(ServerBinary.path())

/** As [start], with another binary. */
public fun Mokksy.Companion.start(binary: String): Mokksy {
    val server = ServerBinary.start(binary)
    return Mokksy(server.baseUrl(), server::close)
}

/**
 * Connects to `MOKKSY_URL`, or starts a local server when it is not set. Closing a remote connection leaves the
 * server running.
 */
public suspend fun Mokksy.Companion.open(): Mokksy = open(null, null)

/** As [open]; a [url] wins over `MOKKSY_URL`. */
public suspend fun Mokksy.Companion.open(url: String?): Mokksy = open(url, null)

/** As [open]; [binary] starts the local server. */
public suspend fun Mokksy.Companion.open(
    url: String?,
    binary: String?,
): Mokksy {
    // [CLIENT-12]
    val selectedUrl = url ?: System.getenv("MOKKSY_URL")
    return if (selectedUrl != null) connect(selectedUrl) else start(binary ?: ServerBinary.path())
}

private val sharedLock = Mutex()
private var sharedServer: Mokksy? = null
private var sharedHookRegistered = false

/**
 * The one server of this JVM, started by [open] on first use and shared by every caller, for example all
 * test classes of a suite. It stops on [stopShared] or when the JVM exits. The returned view's
 * [Mokksy.close] leaves the server running.
 */
public suspend fun Mokksy.Companion.shared(): Mokksy =
    sharedLock.withLock {
        val server =
            sharedServer ?: open().also {
                sharedServer = it
                if (!sharedHookRegistered) {
                    sharedHookRegistered = true
                    Runtime.getRuntime().addShutdownHook(Thread { runBlocking { Mokksy.stopShared() } })
                }
            }
        server.sharedView()
    }

/** Stops the server of [shared], if it was started; the next [shared] starts a new one. */
public suspend fun Mokksy.Companion.stopShared() {
    sharedLock.withLock {
        sharedServer?.close()
        sharedServer = null
    }
}
