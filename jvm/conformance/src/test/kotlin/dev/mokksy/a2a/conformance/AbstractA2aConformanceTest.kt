package dev.mokksy.a2a.conformance

import dev.mokksy.a2a.client.A2AClientFactory
import dev.mokksy.kotlin.client.a2a.A2aMock
import dev.mokksy.kotlin.client.MokksyServer
import dev.mokksy.kotlin.client.start
import io.ktor.client.request.header
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.AfterAll
import java.util.UUID

private val server: MokksyServer by lazy {
    MokksyServer.start().also { s -> Runtime.getRuntime().addShutdownHook(Thread { s.close() }) }
}

/** Each test owns a URL prefix on one shared Rust server, so tests are parallel-safe. */
internal abstract class AbstractA2aConformanceTest {
    protected val a2aServer = A2aMock(server)

    protected val client =
        A2AClientFactory.create(
            baseUrl = a2aServer.baseUrl(),
            defaultRequestConfigurer = { header("X-Test-Header", "test-header-value") },
            requestConfigurer = { header("X-Request-ID", "${UUID.randomUUID()}") },
        )

    @AfterEach
    suspend fun verifyAllRequestsMatched() {
        a2aServer.verifyNoUnexpectedRequests()
    }

    @AfterEach
    suspend fun closeClient() = client.close()
}
