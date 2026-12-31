package dev.mokksy.docs.mokksy

import dev.mokksy.client.Mokksy as JavaMokksy
import dev.mokksy.kotlin.client.MokksyServer
import kotlinx.coroutines.runBlocking

// Both JVM clients exercise the same server, using their own scoped views.
internal val sharedMokksy: MokksyServer by lazy {
    runBlocking { MokksyServer.connect(JavaMokksy.shared().baseUrl()) }.also { client ->
        Runtime.getRuntime().addShutdownHook(Thread { client.close() })
    }
}
