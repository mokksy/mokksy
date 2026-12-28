package dev.mokksy.kotlin.client

import com.sun.net.httpserver.HttpServer
import io.kotest.assertions.assertSoftly
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.collections.shouldNotBeEmpty
import io.kotest.matchers.longs.shouldBePositive
import io.kotest.matchers.maps.shouldContain
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldEndWith
import io.kotest.matchers.string.shouldStartWith
import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.http.ContentType
import io.ktor.http.contentType
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.decodeFromJsonElement
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import java.net.InetSocketAddress
import kotlin.random.Random

private const val BODY =
    """{"model":"gpt-6-luna","n":5,"none":null,"a/b":1,"m~n":2,"messages":[{"role":"user","content":"hi"}]}"""

internal class JournalTest {
    @Serializable
    data class Message(
        val role: String,
        val content: String,
    )

    private val server = mokksy.scope()
    private val path = "/journal-${Random.nextLong().toULong()}"
    private val http = HttpClient()

    @AfterEach
    fun close() {
        http.close()
        server.close()
    }

    private suspend fun post(
        target: String,
        body: String = BODY,
    ): Int =
        http
            .post(server.baseUrl() + target) {
                contentType(ContentType.Application.Json)
                header("x-test", "yes")
                setBody(body)
            }.status.value

    private suspend fun get(target: String): Int = http.get(server.baseUrl() + target).status.value

    @Test
    suspend fun `a journal entry has typed fields`() {
        // [CLIENT-35, CLIENT-31]
        val stub = server.stub(HttpStub.Method.POST, path).reply("ok")
        post("$path?a=1&b=2")

        val requests = stub.requests()

        requests shouldHaveSize 1
        assertSoftly(requests.single()) {
            method shouldBe "POST"
            path shouldBe this@JournalTest.path
            query shouldBe "a=1&b=2"
            headers shouldContain ("x-test" to "yes")
            server.baseUrl() shouldEndWith "/${scope.shouldNotBeNull()}"
            matchedStub shouldBe stub.id
            closestStub.shouldBeNull()
            receivedAtMs.shouldBePositive()
        }
        server.requests().map { it.matchedStub } shouldContainExactly listOf(stub.id)
    }

    @Test
    suspend fun `body reads JSON pointers as JSON elements`() {
        // [CLIENT-35]
        val stub = server.stub(HttpStub.Method.POST, path).reply("ok")
        post(path)

        val request = stub.requests().single()

        assertSoftly(request) {
            body() shouldBe Json.parseToJsonElement(BODY)
            body("") shouldBe body()
            body("/model") shouldBe JsonPrimitive("gpt-6-luna")
            body("/n") shouldBe JsonPrimitive(5)
            body("/messages/0/content") shouldBe JsonPrimitive("hi")
            body("/a~1b") shouldBe JsonPrimitive(1)
            body("/m~0n") shouldBe JsonPrimitive(2)
            body("/none") shouldBe JsonNull
            Json.decodeFromJsonElement<Message>(body("/messages/0").shouldNotBeNull()) shouldBe Message("user", "hi")
        }
    }

    @Test
    suspend fun `body gives null for a missing value`() {
        // [CLIENT-35]
        val stub = server.stub(HttpStub.Method.POST, path).reply("ok")
        post(path)

        val request = stub.requests().single()

        assertSoftly(request) {
            body("/missing").shouldBeNull()
            body("/messages/1").shouldBeNull()
            body("/messages/01").shouldBeNull()
            body("/messages/-").shouldBeNull()
            body("/m~2n").shouldBeNull()
            body("/model/x").shouldBeNull()
        }
        shouldThrow<IllegalArgumentException> { request.body("model") }
    }

    @Test
    suspend fun `a request without a body has a JSON null body`() {
        // [CLIENT-35]
        val stub = server.stub(HttpStub.Method.GET, path).reply("ok")
        get(path)

        val request = stub.requests().single()

        request.body() shouldBe JsonNull
        request.body("/model").shouldBeNull()
    }

    @Test
    suspend fun `an unmatched request names its closest stub`() {
        // [CLIENT-35]
        val stub = server.stub(HttpStub.Method.POST, path).header("x-need", "yes").reply("ok")
        post(path) shouldBe 404

        val unmatched = server.unmatchedRequests()

        unmatched shouldHaveSize 1
        assertSoftly(unmatched.single()) {
            matchedStub.shouldBeNull()
            closestStub.shouldNotBeNull {
                id shouldBe stub.id
                name.shouldBeNull()
                failed.shouldNotBeEmpty()
            }
        }
    }

    @Test
    suspend fun `verifyNoUnexpectedRequests lists the misses with their failed conditions`() {
        // [CLIENT-40, CLIENT-35]
        val name = "needs-header-${Random.nextLong().toULong()}"
        val stub =
            server.register(
                """{"name":"$name","method":"POST","path":"$path","headers":{"x-need":"yes"},""" +
                    """"respond":{"kind":"raw","body":"ok"}}""",
            )
        post("$path?q=1") shouldBe 404

        val closest = server.unmatchedRequests().single().closestStub
        closest.shouldNotBeNull {
            id shouldBe stub.id
            this.name shouldBe name
        }
        shouldThrow<AssertionError> { server.verifyNoUnexpectedRequests() }.message shouldBe
            "Unexpected requests:\n  POST $path?q=1\n" + closest.failed.joinToString("\n") { "    - $it" }
    }

    @Test
    suspend fun `verify passes on the exact count`() {
        // [CLIENT-34]
        val stub = server.stub(HttpStub.Method.GET, path).reply("ok")
        stub.verify(0)
        get(path)
        get(path)

        stub.verify(2)
    }

    @Test
    suspend fun `verify counts a consumed once stub`() {
        // [CLIENT-34]
        val stub = server.stub(HttpStub.Method.GET, path).once().reply("ok")
        get(path) shouldBe 200
        get(path) shouldBe 404

        stub.verify(1)
    }

    @Test
    suspend fun `verify lists the near misses on a mismatch`() {
        // [CLIENT-34]
        val stub = server.stub(HttpStub.Method.POST, path).header("x-need", "yes").reply("ok")
        post("$path?q=1")

        val failure = shouldThrow<AssertionError> { stub.verify(1) }

        failure.message shouldContain "served 0 request(s), expected 1"
        failure.message shouldContain "Unmatched requests that came closest:\n  POST $path?q=1\n    - "
    }

    @Test
    suspend fun `verify reports when no request came close`() {
        // [CLIENT-34]
        val stub = server.stub(HttpStub.Method.GET, path).reply("ok")
        get(path)

        val failure = shouldThrow<AssertionError> { stub.verify(2) }

        failure.message shouldContain "Stub ${stub.id} served 1 request(s), expected 2"
        failure.message shouldContain "no unmatched request came close to this stub"
    }

    @Test
    suspend fun `verify rejects a negative count`() {
        // [CLIENT-34]
        val stub = server.stub(HttpStub.Method.GET, path).reply("ok")

        shouldThrow<IllegalArgumentException> { stub.verify(-1) }
    }

    @Test
    suspend fun `register returns a stub that can be verified`() {
        // [CLIENT-22, CLIENT-34]
        val name = "ping-${Random.nextLong().toULong()}"
        val stub =
            server.register("""{"name":"$name","method":"GET","path":"$path","respond":{"kind":"raw","body":"pong"}}""")
        get(path)

        stub.verify(1)
        stub.requests().map { it.path } shouldContainExactly listOf(path)
        shouldThrow<AssertionError> { stub.verify(0) }.message shouldContain "${stub.id} ($name)"
        stub.remove() shouldBe true
    }

    @Test
    suspend fun `agentCard returns a stub that can be verified`() {
        // [CLIENT-22, CLIENT-25]
        val card = server.agentCard(path, """{"name":"Test agent"}""")
        get("$path/.well-known/agent-card.json")

        card.verify(1)
    }

    @Test
    suspend fun `verifyNoUnexpectedRequests lists the misses`() {
        // [CLIENT-40]
        server.verifyNoUnexpectedRequests()
        get(path)

        // failed conditions follow when another test's server-wide stub came closest
        shouldThrow<AssertionError> { server.verifyNoUnexpectedRequests() }.message shouldStartWith
            "Unexpected requests:\n  GET $path"
    }

    @Test
    suspend fun `journal reads fail when the server refuses`() {
        // [CLIENT-35]
        val refusing = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        refusing.createContext("/") { exchange ->
            exchange.sendResponseHeaders(if (exchange.requestURI.path == "/__mokksy/health") 200 else 500, -1)
            exchange.close()
        }
        refusing.start()
        try {
            MokksyServer.connect("http://127.0.0.1:${refusing.address.port}").use { client ->
                shouldThrow<IllegalStateException> { client.requests() }.message shouldContain "500"
                shouldThrow<IllegalStateException> { client.unmatchedRequests() }.message shouldContain "500"
                shouldThrow<IllegalStateException> { RegisteredStub(client, "gone").requests() }
            }
        } finally {
            refusing.stop(0)
        }
    }
}
