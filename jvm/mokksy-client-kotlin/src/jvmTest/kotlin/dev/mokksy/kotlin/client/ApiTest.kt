package dev.mokksy.kotlin.client

import dev.mokksy.kotlin.client.a2a.A2aMock
import com.sun.net.httpserver.HttpServer
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import io.kotest.matchers.throwable.shouldHaveMessage
import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import org.junit.jupiter.api.Test
import java.net.InetSocketAddress
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Duration.Companion.microseconds
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

private suspend fun ChatApi<*, *, *, *>.askForWeather() =
    reply { toolCall("get_weather", mapOf("city" to "Tallinn")) }

internal class ApiTest {
    @Test
    suspend fun `values the types cannot check fail before any request`() {
        // [CLIENT-109, CLIENT-98]
        val scope = mokksy.scope()
        val chat = scope.openai.chat()
        listOf<suspend () -> Unit>(
            { chat reply {} },
            { chat.replyText("x") { delay = (-1).milliseconds } },
            { chat.replyText("x") { delay = 1.microseconds } },
            { chat.replyText("x") { text = "y" } },
            { chat.replyStream(listOf("x")) { chunks = listOf("y") } },
            { chat.replyError(200) { message = "x" } },
            { chat.replyError(429) {} },
            { chat.replyError(429) { message = "x"; retryAfter = (-1).seconds } },
            { scope.post("/a").replyError(500) {} },
            { scope.post("/a").replyError(500) { message = "x"; json = 1 } },
            { scope.get("/a").replyStatus(99) },
            { scope.get("/a").replyText("x") { status = 204 } },
            { scope.get("/a") reply {} },
            { scope.get("/a").replyJson(mapOf("x" to Double.NaN)) },
            { scope.openai.embeddings().replyEmbeddings() },
            { scope.openai.moderations() reply {} },
            { scope.gemini.generateContent().reply { blockReason = "SAFETY"; text = "x" } },
            { scope.gemini.countTokens().reply(-1) },
            { scope.post("/a") { body("/x", kotlinx.serialization.json.JsonNull) } replyText "x" },
        ).forEach { call -> shouldThrow<IllegalArgumentException> { call() } }
        shouldThrow<IllegalArgumentException> { StreamScript().send("x") { delay = (-1).milliseconds } }
        shouldThrow<IllegalArgumentException> { StreamScript((-1).milliseconds) }
        shouldThrow<IllegalArgumentException> { Match.near(Double.NaN) }
        scope.requests() shouldBe emptyList()
        // a rejected reply leaves its builder unfinished
        shouldThrow<IllegalStateException> { scope.close() }
    }

    @Test
    fun `closing a scope resets it, then names every unfinished builder once`() {
        // [CLIENT-110]
        val scope = mokksy.scope()
        scope.openai.chat { model = "m" }
        scope.get("/x")
        val failure = shouldThrow<IllegalStateException> { scope.close() }
        failure.message!!.lines().count { "ApiTest.kt" in it } shouldBe 2
        scope.close()
    }

    @Test
    suspend fun `onOpen and onMessage builders count as unfinished`() {
        // [CLIENT-110, CLIENT-114]
        shouldThrow<IllegalStateException> { mokksy.withScope { it.webSocket("/w").onOpen() } }
        shouldThrow<IllegalStateException> { mokksy.withScope { it.webSocket("/w").onMessage() } }
    }

    @Test
    suspend fun `withScope keeps the failure of its block`() {
        // [CLIENT-111]
        shouldThrow<UnsupportedOperationException> {
            mokksy.withScope<Unit> {
                it.get("/x")
                throw UnsupportedOperationException("mine")
            }
        } shouldHaveMessage "mine"
    }

    /** A server whose `reset` fails. */
    private suspend fun withBrokenReset(block: suspend (Mokksy) -> Unit) {
        val http = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        http.createContext("/") { exchange ->
            val status = if (exchange.requestURI.path.endsWith("/__mokksy/reset")) 500 else 200
            exchange.sendResponseHeaders(status, -1)
            exchange.close()
        }
        http.start()
        try {
            Mokksy.connect("http://127.0.0.1:${http.address.port}").use { block(it) }
        } finally {
            http.stop(0)
        }
    }

    @Test
    suspend fun `a failed cleanup is suppressed under the failure of the block`() {
        // [CLIENT-111, KT-71]
        withBrokenReset { server ->
            val failure =
                shouldThrow<UnsupportedOperationException> {
                    server.withScope<Unit> { throw UnsupportedOperationException("mine") }
                }
            failure shouldHaveMessage "mine"
            failure.suppressed.single().message shouldContain "Reset failed"

            shouldThrow<IllegalStateException> { server.withScope { } }.message shouldContain "Reset failed"
        }
    }

    @Test
    suspend fun `a cancelled block stays cancelled with an unfinished builder`() {
        // [CLIENT-111, KT-71]
        val failure =
            shouldThrow<CancellationException> {
                mokksy.withScope<Unit> {
                    it.get("/x")
                    throw CancellationException("stop")
                }
            }
        failure shouldHaveMessage "stop"
        // the unfinished stub is only logged: it neither replaces nor joins the cancellation
        failure.suppressedExceptions.size shouldBe 0
    }

    @Test
    fun `the call site of a builder made inside a stdlib function is the user's line`() {
        // [CLIENT-110]
        val scope = mokksy.scope()
        lazy { scope.get("/x") }.value
        val failure = shouldThrow<IllegalStateException> { scope.close() }
        failure.message!!.lines()[1] shouldContain "ApiTest.kt"
    }

    @Test
    suspend fun `a narrowing block reads what the prefix set`() {
        // [KT-34, KT-84]
        mokksy.withScope { scope ->
            var read = emptyList<Any?>()
            val chat =
                scope.openai.chat {
                    model = "m"
                    temperature = 0.5
                    seed = 7
                }
            chat {
                read = listOf(model, temperature, seed)
                temperature = temperature?.plus(0.25)
                read = read + temperature
            } replyText "x"
            read shouldBe listOf("m", 0.5, 7L, 0.75)

            val tool = scope.mcp { toolName = "echo" }
            tool { read = listOf(toolName, promptName) }.replyToolText("x")
            read shouldBe listOf("echo", null)
            shouldThrow<IllegalArgumentException> { tool { promptName = "p" } }
            tool {
                promptName = null
                read = listOf(toolName)
                toolName = null
                promptName = "p"
                read = read + toolName + promptName
            }.replyToolText("x")
            read shouldBe listOf("echo", null, "p")
        }
    }

    @Test
    suspend fun `MCP and A2A results take any JSON value, and an id is a string or a number`() {
        // [CLIENT-100, CLIENT-109]
        mokksy.withScope { scope ->
            scope.mcp("/m").replyResult(listOf(1, 2))
            scope.a2a { method = "m" }.replyResult("done")
            scope.a2a("/e").replyEvents(listOf(1, "two"))
            HttpClient().use { http ->
                http
                    .post(scope.baseUrl() + "/m") { setBody("""{"jsonrpc":"2.0","id":1,"method":"x"}""") }
                    .bodyAsText() shouldContain "\"result\":[1,2]"
            }
            val a2a = scope.a2a("/i")
            shouldThrow<IllegalArgumentException> { a2a.replyResult("x") { responseId = listOf(1) } }
            a2a.replyResult("x") { responseId = 1 }
        }
    }

    @Test
    suspend fun `extending or answering a builder finishes it, and a server rejection does too`() {
        // [CLIENT-110, CLIENT-93]
        mokksy.withScope { scope ->
            val prefix = scope.openai.chat { model = "m" }
            prefix { userMessageContains("a") }.once().priority(2).named("n") replyText "x"
            shouldThrow<IllegalStateException> { scope.webSocket("/w").onOpen().reply(StreamScript().error("no")) }
        }
    }

    @Test
    suspend fun `a status reply, a priority and retryAfter go on the wire`() {
        // [CLIENT-104, CLIENT-105, CLIENT-106]
        mokksy.withScope { scope ->
            val path = "/api-test"
            scope.get(path).replyText("ok")
            scope.get(path).replyError(503) {
                json = mapOf("why" to "busy")
                retryAfter = 1500.milliseconds
            }
            HttpClient().use { http ->
                val response = http.get(scope.baseUrl() + path)
                response.status.value shouldBe 503
                response.headers["retry-after"] shouldBe "2"
                response.bodyAsText() shouldContain "busy"
                response.bodyAsText() shouldNotContain "ok"
            }
        }
    }

    @Test
    suspend fun `one helper serves every chat provider`() {
        // [CLIENT-68]
        val seen = AtomicReference(0)
        mokksy.withScope { scope ->
            listOf<ChatApi<*, *, *, *>>(
                scope.openai.chat(),
                scope.openai.responses(),
                scope.anthropic.messages(),
                scope.gemini.generateContent(),
                scope.ollama.chat(),
            ).forEach {
                it.askForWeather()
                seen.updateAndGet { n -> n + 1 }
            }
        }
        seen.get() shouldBe 5
    }

    @Test
    suspend fun `reply blocks without their result, flow or card are rejected`() {
        // [KT-44]
        // on the whole server, which tracks no unfinished builders
        val a2a = A2aMock(mokksy)
        shouldThrow<IllegalArgumentException> { a2a.getTask() reply {} }
        shouldThrow<IllegalArgumentException> { a2a.sendMessage() reply {} }
        shouldThrow<IllegalArgumentException> { a2a.createTaskPushNotificationConfig() reply {} }
        shouldThrow<IllegalArgumentException> { a2a.sendMessageStreaming() reply {} }
        shouldThrow<IllegalArgumentException> { a2a.agentCard() reply {} }
        shouldThrow<IllegalArgumentException> { a2a.getExtendedAgentCard() reply {} }
    }
}
