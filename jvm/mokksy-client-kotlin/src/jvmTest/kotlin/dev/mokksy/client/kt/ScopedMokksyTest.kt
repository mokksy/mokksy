package dev.mokksy.client.kt

import dev.mokksy.client.kt.mokksy as sharedMokksy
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
