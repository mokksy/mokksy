package dev.mokksy.gemini.conformance

import dev.mokksy.client.kt.MokksyServer
import dev.mokksy.client.kt.start

/** One Rust server per JVM shared by all tests; random values keep tests parallel-safe. */
internal val mokksy: MokksyServer by lazy {
    MokksyServer.start().also { s -> Runtime.getRuntime().addShutdownHook(Thread { s.close() }) }
}
