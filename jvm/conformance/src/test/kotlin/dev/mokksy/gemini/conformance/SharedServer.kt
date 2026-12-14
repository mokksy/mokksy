package dev.mokksy.gemini.conformance

import dev.mokksy.kotlin.MokksyServer
import dev.mokksy.kotlin.start

/** One Rust server per JVM shared by all tests; random values keep tests parallel-safe. */
internal val mokksy: MokksyServer by lazy {
    MokksyServer.start().also { s -> Runtime.getRuntime().addShutdownHook(Thread { s.close() }) }
}
