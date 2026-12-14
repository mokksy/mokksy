package dev.mokksy.kotlin.client

import dev.mokksy.server.ServerBinary
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Starts a local server on an ephemeral port; [MokksyServer.close] stops it. The binary is the one
 * [ServerBinary.path] finds, so `mokksy` needs no installation.
 *
 * ```kotlin
 * MokksyServer.start().use { mokksy -> /* ... */ }
 * ```
 */
public fun MokksyServer.Companion.start(binary: String = ServerBinary.path()): MokksyServer {
    val server = ServerBinary.start(binary)
    return MokksyServer(server.baseUrl(), server::close)
}

/**
 * Connects to [url] or `MOKKSY_URL`, or starts a local server with [binary] when neither is set.
 * Closing a remote connection leaves the server running.
 */
public suspend fun MokksyServer.Companion.open(url: String? = null, binary: String? = null): MokksyServer {
    // [CLIENT-12]
    val selectedUrl = url ?: System.getenv("MOKKSY_URL")
    return if (selectedUrl != null) connect(selectedUrl) else start(binary ?: ServerBinary.path())
}

private val sharedLock = Mutex()
private var sharedServer: MokksyServer? = null
private var sharedHookRegistered = false

/**
 * The one server of this JVM, started by [open] on first use and shared by every caller, for example all
 * test classes of a suite. It stops on [stopShared] or when the JVM exits. The returned view's
 * [MokksyServer.close] leaves the server running.
 */
public suspend fun MokksyServer.Companion.shared(): MokksyServer =
    sharedLock.withLock {
        val server =
            sharedServer ?: open().also {
                sharedServer = it
                if (!sharedHookRegistered) {
                    sharedHookRegistered = true
                    Runtime.getRuntime().addShutdownHook(Thread { runBlocking { MokksyServer.stopShared() } })
                }
            }
        server.sharedView()
    }

/** Stops the server of [shared], if it was started; the next [shared] starts a new one. */
public suspend fun MokksyServer.Companion.stopShared() {
    sharedLock.withLock {
        sharedServer?.close()
        sharedServer = null
    }
}
