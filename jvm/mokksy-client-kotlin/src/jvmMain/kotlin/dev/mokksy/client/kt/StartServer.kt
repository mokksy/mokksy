package dev.mokksy.client.kt

import dev.mokksy.server.ServerBinary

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
