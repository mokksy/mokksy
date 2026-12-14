package dev.mokksy.kotlin.client

import dev.mokksy.kotlin.client.mokksy as sharedMokksy
import org.junit.jupiter.api.AfterEach

/** Keeps registrations, SDK requests and teardown verification in the same scope. */
internal abstract class ScopedMokksyTest {
    protected val mokksy: MokksyServer = sharedMokksy.scope()

    @AfterEach
    suspend fun afterEach() {
        try {
            mokksy.verifyNoUnexpectedRequests()
        } finally {
            mokksy.reset()
        }
    }
}
