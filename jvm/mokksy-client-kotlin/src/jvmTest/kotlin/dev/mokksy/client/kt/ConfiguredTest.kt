package dev.mokksy.client.kt

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import org.junit.jupiter.api.Test

internal class ConfiguredTest {
    @Test
    suspend fun `open connects to an explicit URL without owning the server`() {
        // [CLIENT-12]
        MokksyServer.start().use { local ->
            MokksyServer.open(url = local.baseUrl(), binary = "/no/such/mokksy").use { remote ->
                remote.baseUrl() shouldBe local.baseUrl()
            }
            MokksyServer.connect(local.baseUrl()).close()
        }
    }

    @Test
    suspend fun `shared views use one server and closing one leaves it running`() {
        // [CLIENT-65]
        val first = MokksyServer.shared()
        val second = MokksyServer.shared()
        second.baseUrl() shouldBe first.baseUrl()
        first.close()
        second.scope().use { it.stream("/shared-${first.baseUrl().hashCode()}").replyLive() }
    }

    @Test
    suspend fun `open rejects an invalid URL`() {
        // [CLIENT-12]
        listOf(
            "",
            "localhost:8080",
            "/relative",
            "ftp://host",
            "http://",
            "http:///x",
            "http://:8080",
            "http:// bad",
        ).forEach { url ->
            shouldThrow<IllegalArgumentException> { MokksyServer.open(url = url) }
        }
    }

    @Test
    fun `start fails when the explicit executable is missing`() {
        // [CLIENT-13]
        val binary = "/no/such/mokksy"
        shouldThrow<IllegalStateException> { MokksyServer.start(binary) }.message shouldContain binary
    }
}
