package dev.mokksy.docs.mokksy.quickstart

import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Test

class QuickStartKotlinTest {
    @Test
    fun `kotlin example runs`() {
        // [CLIENT-30, SRV-73]
        runBlocking { main() }
    }
}
