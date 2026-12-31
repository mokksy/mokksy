package dev.mokksy.kotlin.client

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.string.shouldContain
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.parallel.Isolated

@Isolated // changes the mokksy.bin system property
internal class LocalServerTest {
    @Test
    fun `start finds the binary through mokksy bin`() {
        // [KT-10, CLIENT-94]
        val missing = "/no/such/mokksy"
        val previous = System.getProperty("mokksy.bin")
        System.setProperty("mokksy.bin", missing)
        try {
            shouldThrow<IllegalStateException> { Mokksy.start() }.message shouldContain missing
        } finally {
            if (previous == null) System.clearProperty("mokksy.bin") else System.setProperty("mokksy.bin", previous)
        }
    }
}
