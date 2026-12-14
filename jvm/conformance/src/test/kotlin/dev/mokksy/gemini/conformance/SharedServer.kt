package dev.mokksy.gemini.conformance

import dev.mokksy.kotlin.client.MokksyServer
import dev.mokksy.kotlin.client.start

/** One Rust server per JVM shared by all tests; random values keep tests parallel-safe. */
internal val mokksy: MokksyServer by lazy {
    MokksyServer.start().also { s -> Runtime.getRuntime().addShutdownHook(Thread { s.close() }) }
}
