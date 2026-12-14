package dev.mokksy.kotlin.client

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.request.post
import io.ktor.client.statement.bodyAsText
import org.junit.jupiter.api.Test
import kotlin.random.Random
import kotlin.time.Duration.Companion.milliseconds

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

    @Test
    suspend fun `closing a connected client leaves the remote server running`() {
        // [CLIENT-11]
        MokksyServer.start().use { local ->
            MokksyServer.connect(local.baseUrl()).close()

            HttpClient().use { it.get("${local.baseUrl()}/__mokksy/health").status.value shouldBe 200 }
        }
    }

    @Test
    suspend fun `closing a started client stops the server`() {
        // [CLIENT-11]
        val local = MokksyServer.start()
        val url = local.baseUrl()
        local.close()

        shouldThrow<Exception> { HttpClient().use { it.get("$url/__mokksy/health") } }
    }

    @Test
    suspend fun `replyScript sends chunks and errors in order`() {
        // [CLIENT-60]
        val path = "/script-${Random.nextInt(1_000_000)}"
        mokksy.withScope { scope ->
            scope.stream(path).replyScript(
                StreamScript()
                    .chunk("one")
                    .chunkJson("""{"n":2}""", 30.milliseconds)
                    .error("boom"),
            )

            val expected =
                """
                data: one

                data: {"n":2}

                event: error
                data: boom


                """.trimIndent()
            HttpClient().use { it.post(scope.baseUrl() + path).bodyAsText() } shouldBe expected
        }
    }
}
