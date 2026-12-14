package dev.mokksy.kotlin.client

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.toKString
import platform.posix.getenv

private var connected: MokksyServer? = null

@OptIn(ExperimentalForeignApi::class)
internal actual suspend fun testServer(): MokksyServer =
    connected ?: MokksyServer
        .connect(requireNotNull(getenv("MOKKSY_URL")) { "set MOKKSY_URL to a running mokksy" }.toKString())
        .also { connected = it }
