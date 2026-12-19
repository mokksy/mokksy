package dev.mokksy.docs.mokksy

import dev.mokksy.client.MokksyServer as JavaMokksyServer
import dev.mokksy.kotlin.client.MokksyServer
import kotlinx.coroutines.runBlocking

// Both JVM clients exercise the same server, using their own scoped views.
internal val sharedMokksy: MokksyServer by lazy {
    runBlocking { MokksyServer.connect(JavaMokksyServer.shared().baseUrl()) }.also { client ->
        Runtime.getRuntime().addShutdownHook(Thread { client.close() })
    }
}
