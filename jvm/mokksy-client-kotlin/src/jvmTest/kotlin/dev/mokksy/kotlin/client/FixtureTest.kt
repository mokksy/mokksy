package dev.mokksy.kotlin.client

import com.sun.net.httpserver.HttpServer
import io.kotest.assertions.json.shouldEqualJson
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import org.junit.jupiter.api.Test
import java.net.InetSocketAddress
import java.nio.file.Files
import java.nio.file.Path
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/** The stub payloads must equal the minimal ones of `rust/crates/mokksy-client/fixtures`. */
internal class FixtureTest {
    private val fixtures = Path.of("../../rust/crates/mokksy-client/fixtures")

    private suspend fun assertSends(
        fixture: String,
        call: suspend (Mokksy) -> Unit,
    ) {
        assertPayload(Files.readString(fixtures.resolve("$fixture.json")), call)
    }

    private suspend fun assertPayload(expected: String, call: suspend (Mokksy) -> Unit) {
        val sent = sent(call)
        sent.size shouldBe 1
        sent.single() shouldEqualJson expected
    }

    private suspend fun sent(call: suspend (Mokksy) -> Unit): List<String> {
        val sent = mutableListOf<String>()
        val http = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        http.createContext("/") { exchange ->
            val path = exchange.requestURI.path
            val request = exchange.requestBody.readAllBytes().decodeToString()
            if (path == "/__mokksy/stubs") sent += request
            val body = (if (path == "/__mokksy/stubs") """{"id":"s1"}""" else "ok").toByteArray()
            exchange.sendResponseHeaders(if (path == "/__mokksy/stubs") 201 else 200, body.size.toLong())
            exchange.responseBody.write(body)
            exchange.close()
        }
        http.start()
        try {
            Mokksy.connect("http://127.0.0.1:${http.address.port}").use { call(it) }
        } finally {
            http.stop(0)
        }
        return sent
    }

    private suspend fun <S> assertReusable(
        prefix: S,
        derive: (S) -> S,
        reply: suspend (S) -> RegisteredStub,
    ) {
        reply(prefix)
        reply(derive(prefix))
        reply(prefix)
    }

    @Test
    suspend fun `builder methods return copies`() {
        // [CLIENT-93, KT-84]
        val sent =
            sent { mokksy ->
                assertReusable(mokksy.openai.chat { model = "m" }, {
                    it {
                        header("h", "1")
                        query("q", "1")
                        bodyContains("b")
                        userMessageContains("u")
                    }.once().priority(3).named("n").recordResponse(true)
                }) { it.replyStream(listOf("x")) }
                assertReusable(mokksy.gemini.generateContent { model = "m" }, {
                    it { model = "other" }
                }) { it.replyText("x") }
                assertReusable(mokksy.stream("/s"), { it.framing(StreamStub.Framing.NDJSON) }) { it.replyLive() }
                assertReusable(mokksy.webSocket("/w").replyHeader("a", "1"), {
                    it.replyHeader("b", "2")
                }) { it.onOpen().reply(StreamScript()) }
                assertReusable(mokksy.openai.responses { model = "m" }, { it { inputContains("a") } }) {
                    it replyText "x"
                }
                assertReusable(mokksy.openai.moderations { model = "m" }, { it { inputContains("a") } }) {
                    it reply { flagged = true }
                }
                assertReusable(mokksy.openai.embeddings { model = "m" }, { it { inputContains("a") } }) {
                    it.replyEmbeddings(floatArrayOf(1f))
                }
                assertReusable(mokksy.ollama.generate { model = "m" }, { it { promptContains("a") } }) {
                    it replyText "x"
                }
                assertReusable(mokksy.a2a("/a") { method = "m" }, { it { header("h", "1") } }) {
                    it.replyResult(mapOf("a" to 1))
                }
                assertReusable(mokksy.webSocket("/w").onMessage(), { it { bodyContains("a") } }) {
                    it.reply(StreamScript())
                }
            }
        sent.size shouldBe 30
        sent.chunked(3).forEach { (before, derived, after) ->
            derived shouldNotBe before
            after shouldBe before
        }
    }

    @Test
    suspend fun `a priority on a chat error replaces only the number`() {
        // [CLIENT-105]
        assertPayload(
            """
            {"method":"POST","path":"/v1/chat/completions","match":[{"path":"method","equals":"POST"}],
             "reply":{"kind":"openai.error","status":500,"message":"x"}}
            """,
        ) { it.openai.chat().priority(0).replyError(500) { message = "x" } }
    }

    @Test
    fun `scripts are immutable`() {
        // [CLIENT-93]
        val script = StreamScript().send("a")
        script.send("b").abort()
        script.steps.size shouldBe 1
    }

    @Test
    suspend fun `the last assignment in a block wins, and narrowing replaces a property`() {
        // [KT-34, KT-84]
        assertPayload(
            """
            {"method":"POST","path":"/v1/responses",
             "match":[{"path":"/model","equals":"m"},{"path":"/input","contains":"u"},
                      {"path":"/stream","equalsOrMissing":false}],
             "reply":{"kind":"openai.responses","text":"x"}}
            """,
        ) {
            val prefix = it.openai.responses { model = "a" }
            prefix {
                model = "b"
                model = "m"
                inputContains("u")
            } replyText "x"
        }
    }

    @Test
    suspend fun `stream and moderation defaults`() {
        // [CLIENT-66, SRV-144]
        assertPayload("""{"method":"POST","path":"/s","reply":{"kind":"stream","steps":[]}}""") {
            it.stream("/s").replyScript(StreamScript())
        }
        assertPayload("""{"method":"POST","path":"/s","reply":{"kind":"live","framing":"raw"}}""") {
            it.stream("/s").framing(StreamStub.Framing.RAW).replyLive()
        }
        assertPayload(
            """{"method":"POST","path":"/v1/moderations","reply":{"kind":"openai.moderation","categories":[]}}""",
        ) { it.openai.moderations() reply { flagged = false } }
        assertPayload(
            """
            {"method":"POST","path":"/v1/chat/completions","match":[{"path":"/stream","equals":true}],
             "reply":{"kind":"openai.chat.stream","chunks":["x"]}}
            """,
        ) {
            it.openai.chat() replyStream {
                responseFlow = kotlinx.coroutines.flow.flowOf("x")
                chunkDelay = kotlin.time.Duration.ZERO
            }
        }
        assertPayload(
            """
            {"method":"GET","path":"/w","reply":{"kind":"websocket","chunkDelayMs":1000,"open":[],"headers":{"a":"1"}}}
            """,
        ) { it.webSocket("/w").replyHeader("a", "1").onOpen().reply(StreamScript(1.seconds)) }
    }

    @Test
    suspend fun `openai chat text`() {
        // [CLIENT-66]
        assertSends("openai-chat-text") { it.openai.chat { model = "gpt-6-luna" }.replyText("Hello") }
    }

    @Test
    suspend fun `openai chat stream`() {
        // [CLIENT-66]
        assertSends("openai-chat-stream") {
            it.openai.chat { model = "gpt-6-luna" }.replyStream(listOf("Hel", "lo"))
        }
    }

    @Test
    suspend fun `openai chat once error`() {
        // [CLIENT-66, CLIENT-105, CLIENT-106]
        assertSends("openai-chat-once-error") {
            it.openai.chat {
                model = "gpt-4o"
                userMessageContains("Tallinn")
            }.once().replyError(429) {
                message = "Slow down"
                retryAfter = 1.seconds
            }
        }
    }

    @Test
    suspend fun `openai chat tool call`() {
        // [CLIENT-66]
        assertSends("openai-chat-tool-call") {
            it.openai.chat {
                model = "gpt-4o"
                userMessageContains("weather")
            } reply { toolCall("get_weather", mapOf("city" to "Tallinn")) }
        }
    }

    @Test
    suspend fun `http post json`() {
        // [CLIENT-66, CLIENT-95]
        assertSends("http-post-json") {
            it.post("/payments").replyJson(mapOf("id" to "pay_1", "status" to "pending")) { status = 201 }
        }
    }

    @Test
    suspend fun `http body matchers`() {
        // [CLIENT-66, CLIENT-96, CLIENT-97, CLIENT-99]
        assertSends("http-body-matchers") {
            it.post("/orders") {
                header("x-tenant", "t-1")
                query("dryRun", "true")
                bodyContains("urgent")
                body("/customerId", 123)
                body("/note", Match.contains("urgent"))
                body("/reference", Match.matches("ord-[0-9]+"))
                body("/total", Match.near(9.99))
                body("/rate", Match.near(0.5, 0.01))
            }.named("urgent order").priority(2).replyStatus(204)
        }
    }

    @Test
    suspend fun `stream script`() {
        // [CLIENT-66, CLIENT-112, CLIENT-113]
        assertSends("stream-script") {
            it.stream("/events").replyScript(
                StreamScript(5.milliseconds)
                    .send("Hel")
                    .send(mapOf("delta" to "lo")) {
                        delay = 10.milliseconds
                        event = "delta"
                    }.error("upstream failed")
                    .abort(),
            )
        }
    }

    @Test
    suspend fun `anthropic text`() {
        // [CLIENT-66]
        assertSends("anthropic-text") { it.anthropic.messages { model = "claude-sonnet-4-5" }.replyText("Hello") }
    }

    @Test
    suspend fun `mcp tool text`() {
        // [CLIENT-66]
        assertSends("mcp-tool-text") {
            it.mcp {
                method = "tools/call"
                toolName = "echo"
            }.replyToolText("pong")
        }
    }

    @Test
    suspend fun `a2a result`() {
        // [CLIENT-66]
        assertSends("a2a-result") {
            it.a2a("/a2a") { method = "SendMessage" }.replyResult(
                mapOf("message" to mapOf("role" to "ROLE_AGENT", "parts" to listOf(mapOf("text" to "hi")))),
            )
        }
    }

    @Test
    suspend fun `ollama chat stream`() {
        // [CLIENT-66]
        assertSends("ollama-chat-stream") {
            it.ollama.chat { model = "llama3.2" }.replyStream(listOf("Hel", "lo"))
        }
    }

    @Test
    suspend fun `gemini generate text`() {
        // [CLIENT-66]
        assertSends("gemini-generate-text") {
            it.gemini.generateContent { model = "gemini-2.0-flash" }.replyText("Hello")
        }
    }

    @Test
    fun `every fixture has a test`() {
        // [CLIENT-66]
        val covered =
            setOf(
                "openai-chat-text", "openai-chat-stream", "openai-chat-once-error", "openai-chat-tool-call",
                "anthropic-text", "mcp-tool-text", "a2a-result", "ollama-chat-stream", "gemini-generate-text",
                "http-get-raw", "http-post-json", "http-body-matchers", "stream-script",
            )
        Files.list(fixtures).use { files ->
            files.map { it.fileName.toString().removeSuffix(".json") }.toList().toSet() shouldBe covered
        }
    }

    @Test
    suspend fun `http get raw`() {
        // [CLIENT-66]
        assertSends("http-get-raw") { it.get("/hello").replyText("hello") }
    }
}
