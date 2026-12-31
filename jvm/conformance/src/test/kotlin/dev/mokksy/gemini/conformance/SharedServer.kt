package dev.mokksy.gemini.conformance

import dev.mokksy.kotlin.client.Mokksy
import dev.mokksy.kotlin.client.start

/** One Rust server per JVM shared by all tests; random values keep tests parallel-safe. */
internal val mokksy: Mokksy by lazy {
    Mokksy.start().also { s -> Runtime.getRuntime().addShutdownHook(Thread { s.close() }) }
}
