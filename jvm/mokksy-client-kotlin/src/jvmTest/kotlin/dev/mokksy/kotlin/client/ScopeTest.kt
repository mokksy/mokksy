package dev.mokksy.kotlin.client

import com.openai.client.okhttp.OpenAIOkHttpClient
import com.openai.models.chat.completions.ChatCompletionCreateParams
import io.kotest.assertions.assertSoftly
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.comparables.shouldBeLessThan
import io.kotest.matchers.shouldBe
import io.ktor.client.HttpClient
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import org.junit.jupiter.api.RepeatedTest
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import org.junit.jupiter.api.Test
import kotlin.time.Duration.Companion.ZERO
import kotlin.time.Duration.Companion.seconds
import kotlin.time.measureTime

internal class ScopeTest {
    @Test
    suspend fun `fixture teardown ignores another scope's unmatched request`() {
        // [CLIENT-40, CLIENT-50]
        val fixture = object : ScopedMokksyTest() {}
        mokksy.withScope { other ->
            HttpClient().use { http ->
                http.post(other.baseUrl() + "/work").status.value shouldBe 404
            }

            fixture.afterEach()
            other.unmatchedRequests().map { it.path } shouldContain "/work"
        }
    }

    private fun ask(server: MokksyServer): String {
        val client = OpenAIOkHttpClient.builder().apiKey("x").baseUrl("${server.baseUrl()}/v1").build()
        val params = ChatCompletionCreateParams.builder().model("gpt-6-luna").addUserMessage("hi").build()
        val completion = client.chat().completions().create(params)
        return completion.choicesOrThrow().first().messageOrThrow().content().orElseThrow()
    }

    /** Every repetition registers the same matchers, and they run in parallel. */
    @RepeatedTest(8)
    suspend fun `identical stubs in parallel scopes do not collide`() {
        // [CLIENT-50, CLIENT-30]
        mokksy.withScope { scope ->
            val reply = "reply of ${scope.baseUrl()}"
            val stub = scope.openai().chat().model("gpt-6-luna") responds { text = reply }

            ask(scope) shouldBe reply
            stub.matchCount() shouldBe 1
            scope.verifyNoUnexpectedRequests()
            stub.remove() shouldBe true
        }
    }

    @Test
    suspend fun `a generic POST serves the matched error once and retains its history`() {
        // [CLIENT-21, CLIENT-26, CLIENT-31, CLIENT-32, SRV-42]
        mokksy.withScope { scope ->
            val stub = scope.stub(HttpStub.Method.POST, "/work").header("X-Team", "blue").matchEquals("/id", "7")
                .matchNear("/ratio", 0.5).bodyContains("submit").once()
                .reply("try later", status = HttpStub.BodyStatus(409))
            HttpClient().use { http ->
                suspend fun submit(team: String) = http.post(scope.baseUrl() + "/work") {
                    header("x-team", team)
                    setBody("""{"id":7,"ratio":0.5000001,"action":"submit"}""")
                }
                submit("red").status.value shouldBe 404
                submit("BLUE").status.value shouldBe 404
                val matched = submit("blue")
                matched.status.value shouldBe 409
                matched.bodyAsText() shouldBe "try later"
                matched.headers["Content-Type"] shouldBe "text/plain"
                submit("blue").status.value shouldBe 404
            }
            stub.matchCount() shouldBe 1
            stub.remove() shouldBe false
        }
    }

    @Test
    suspend fun `status-only replies and malformed payloads can be tested independently`() {
        // [CLIENT-26]
        for (code in listOf(199, 204, 205, 304, 600)) {
            shouldThrow<IllegalArgumentException> { HttpStub.BodyStatus(code) }
        }
        mokksy.withScope { scope ->
            scope.stub(HttpStub.Method.POST, "/empty").reply(status = 204)
            scope.stub(HttpStub.Method.POST, "/bad").reply("{", contentType = "application/json")
            HttpClient().use { http ->
                val empty = http.post(scope.baseUrl() + "/empty")
                empty.status.value shouldBe 204
                empty.bodyAsText() shouldBe ""
                val malformed = http.post(scope.baseUrl() + "/bad")
                malformed.status.value shouldBe 200
                malformed.headers["Content-Type"] shouldBe "application/json"
                malformed.bodyAsText() shouldBe "{"
            }
        }
    }

    @Test
    suspend fun `withScope clears registered stubs and journal after cancellation`(): Unit = coroutineScope {
        // [KT-71]
        val active = CompletableDeferred<Pair<MokksyServer, RegisteredStub>>()
        val job = launch {
            mokksy.withScope { scope ->
                val stub = scope.stream("/work").replyError(503, "busy", "text/plain")
                HttpClient().use { it.post(scope.baseUrl() + "/work").status.value shouldBe 503 }
                stub.matchCount() shouldBe 1
                active.complete(scope to stub)
                awaitCancellation()
            }
        }
        val (scope, stub) = active.await()
        job.cancelAndJoin()
        scope.requests().shouldBeEmpty()
        stub.remove() shouldBe false
    }

    @Test
    suspend fun `rejected raw registrations retain the server diagnostic`() {
        // [CLIENT-22]
        mokksy.withScope { scope ->
            val error = shouldThrow<IllegalStateException> {
                scope.register("""{"path":"/work","respond":{"kind":"unknown-example"}}""")
            }
            assertSoftly(error.message.orEmpty()) {
                this shouldContain "400"
                this shouldContain "unknown-example"
            }
        }
    }

    @Test
    suspend fun `explicit ID is removed as one path segment`() {
        // [CLIENT-33, CLIENT-22]
        mokksy.withScope { scope ->
            val id = "kotlin/a +?#%\"雪"
            val stub = buildJsonObject {
                put("id", id)
                put("path", "/example")
                putJsonObject("respond") {
                    put("kind", "raw")
                    put("body", "ok")
                }
            }
            scope.register(stub.toString()).id shouldBe id
            scope.removeStub(id) shouldBe true
        }
    }

    @Test
    suspend fun `replies inherit fluent timing and can explicitly override it with zero`() {
        // [KT-31]
        mokksy.withScope { scope ->
            val chat = scope.openai().chat().delay(2.seconds).delayBetweenChunks(1.seconds)
            chat responds {
                delay shouldBe 2.seconds
                text = "hello"
            }
            chat respondsStream {
                delay shouldBe 2.seconds
                delayBetweenChunks shouldBe 1.seconds
                delay = ZERO
                delayBetweenChunks = ZERO
                chunks = listOf("hello")
            }
            // the blocks reply from copies
            chat.initialDelay shouldBe 2.seconds
            chat.chunkDelay shouldBe 1.seconds
        }
        mokksy.withScope { scope ->
            val chat = scope.openai().chat().delay(5.seconds)
            chat responds {
                delay = ZERO
                text = "hello"
            }

            measureTime { ask(scope) shouldBe "hello" } shouldBeLessThan 5.seconds
        }
    }

    @Test
    suspend fun `closing a scope removes its stubs`() {
        // [CLIENT-51]
        val stub = mokksy.scope().use { it.openai().chat().replyText("gone") }

        stub.remove() shouldBe false
    }

    @Test
    suspend fun `replyError uses the given status, body and content type`() {
        // [CLIENT-23]
        mokksy.withScope { scope ->
            scope.stream("/broken").replyError(418, "short and stout", "text/plain")

            HttpClient().use { http ->
                val reply = http.post(scope.baseUrl() + "/broken")
                reply.status.value shouldBe 418
                reply.bodyAsText() shouldBe "short and stout"
                reply.headers["Content-Type"] shouldBe "text/plain"
            }
        }
    }
}
