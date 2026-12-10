package dev.mokksy.client.kt.a2a

import dev.mokksy.a2a.client.A2AClientFactory
import dev.mokksy.client.kt.a2a.A2aMock
import dev.mokksy.client.kt.mokksy
import io.github.oshai.kotlinlogging.KotlinLogging
import io.ktor.client.request.header
import org.junit.jupiter.api.AfterEach
import java.util.UUID

/** Each test gets its own URL prefix on the shared Rust server, so tests stay parallel-safe. */
@Suppress("AbstractClassCanBeConcreteClass")
internal abstract class AbstractTest {
    protected val logger = KotlinLogging.logger(name = javaClass.canonicalName!!)
    protected val a2aServer = A2aMock(mokksy)

    protected val client =
        A2AClientFactory.create(
            baseUrl = a2aServer.baseUrl(),
            defaultRequestConfigurer = { header("X-Test-Header", "test-header-value") },
            requestConfigurer = { header("X-Request-ID", "${UUID.randomUUID()}") },
        )

    @AfterEach
    suspend fun afterEach() {
        a2aServer.verifyNoUnexpectedRequests()
    }
}
