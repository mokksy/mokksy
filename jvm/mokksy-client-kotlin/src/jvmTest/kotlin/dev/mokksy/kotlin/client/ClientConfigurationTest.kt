package dev.mokksy.kotlin.client

import dev.mokksy.kotlin.client.anthropic.messages
import dev.mokksy.kotlin.client.a2a.A2aMock
import dev.mokksy.a2a.client.A2AClientFactory
import dev.mokksy.a2a.models.Message
import dev.mokksy.a2a.models.Part
import dev.mokksy.a2a.models.Role
import dev.mokksy.a2a.models.SendMessageParams
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.ktor.client.HttpClient
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import org.junit.jupiter.api.Test
import java.net.URI
import kotlin.random.Random

internal class ClientConfigurationTest {
    @Test
    suspend fun `should match the last value assigned to a spec property`() {
        // [KT-34]
        val expected = "claude-${Random.nextInt(100000)}"
        mokksy.anthropic().messages {
            model = "overridden"
            model = expected
        } responds { text = "last wins" }

        HttpClient().use { http ->
            http
                .post("${mokksy.baseUrl()}/v1/messages") { setBody("""{"model":"$expected"}""") }
                .bodyAsText() shouldContain "last wins"
        }
    }

    @Test
    suspend fun `should verify only requests under the A2A mock path`() {
        // [KT-41, KT-42, CLIENT-40]
        // leaves an unmatched request behind, so it cannot use the shared server
        MokksyServer.start().use { server ->
            val quiet = A2aMock(server)
            val noisy = A2aMock(server)
            HttpClient().use { it.post("${noisy.baseUrl()}/nothing") }

            quiet.verifyNoUnexpectedRequests()
            shouldThrow<AssertionError> { noisy.verifyNoUnexpectedRequests() }.message shouldBe
                "Unexpected requests:\n  POST ${URI(noisy.baseUrl()).path}/nothing"
        }
    }

    @Test
    suspend fun `should report a stub that never matched`() {
        // [CLIENT-41]
        // the check covers every stub, so it cannot use the shared server
        MokksyServer.start().use { server ->
            server.register("""{"path":"/ping","respond":{"kind":"raw"}}""")
            shouldThrow<AssertionError> { server.verifyNoUnmatchedStubs() }.message shouldContain "/ping"

            HttpClient().use { it.post("${server.baseUrl()}/ping") }

            server.verifyNoUnmatchedStubs()
        }
    }

    @Test
    suspend fun `should configure a supplied HttpClient for A2A`() {
        // [CLIENT-20]
        val a2a = A2aMock(mokksy)
        a2a.sendMessage() responds { message(Message("m2", Role.AGENT, listOf(Part.text("configured")))) }

        HttpClient().use { bare ->
            val client = A2AClientFactory.create(a2a.baseUrl(), httpClient = bare)

            val reply = client.sendMessage(SendMessageParams(Message("m1", Role.USER, listOf(Part.text("hi")))))

            reply.result?.message?.parts?.single()?.text shouldBe "configured"
            client.close()
        }
    }
}
