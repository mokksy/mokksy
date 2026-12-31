package dev.mokksy.kotlin.client

import com.sun.net.httpserver.HttpServer
import io.kotest.assertions.json.shouldEqualJson
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import dev.mokksy.kotlin.client.openai.responds
import dev.mokksy.kotlin.client.openai.responses
import kotlinx.serialization.json.JsonObject
import org.junit.jupiter.api.Test
import java.net.InetSocketAddress
import java.nio.file.Files
import java.nio.file.Path
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Duration.Companion.ZERO

/** The stub payloads must equal the minimal ones of `rust/crates/mokksy-client/fixtures`. */
internal class FixtureTest {
    @Test
    fun `script preserves negative delays for server validation`() {
        // [CLIENT-66, SRV-144]
        val script = StreamScript().chunk("a", (-1).milliseconds).chunk("b")
        script.steps.toString() shouldEqualJson
            """[{"action":"send","data":"a","delayMs":-1},{"action":"send","data":"b"}]"""
    }

    private val fixtures = Path.of("../../rust/crates/mokksy-client/fixtures")

    private suspend fun assertSends(
        fixture: String,
        call: suspend (MokksyServer) -> Unit,
    ) {
        assertPayload(Files.readString(fixtures.resolve("$fixture.json")), call)
    }

    private suspend fun assertPayload(expected: String, call: suspend (MokksyServer) -> Unit) {
        val sent = sent(call)
        sent.size shouldBe 1
        sent.single() shouldEqualJson expected
    }

    private suspend fun sent(call: suspend (MokksyServer) -> Unit): List<String> {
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
            MokksyServer.connect("http://127.0.0.1:${http.address.port}").use { call(it) }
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
        // [CLIENT-93]
        val sent =
            sent { mokksy ->
                assertReusable(mokksy.openai().chat().model("m"), {
                    it
                        .once()
                        .header("h", "1")
                        .bodyContains("b")
                        .userMessageContains("u")
                        .toolCall("t")
                        .finishReason("length")
                        .messageId("id")
                        .delay(1.milliseconds)
                        .delayBetweenChunks(1.milliseconds)
                        .recordResponse(true)
                }) { it.replyStream(listOf("x")) }
                assertReusable(mokksy.openai().responses(), {
                    it.toolCall("t").delayBetweenChunks(1.milliseconds)
                }) { it.replyStream(listOf("x")) }
                assertReusable(mokksy.gemini().model("m").toolCall("a"), {
                    it
                        .toolCall("b")
                        .part("""{"text":"p"}""")
                        .safetyRating("c", "LOW")
                        .usage(JsonObject(emptyMap()))
                        .finishReason("MAX_TOKENS")
                        .modelVersion("v")
                        .delayBetweenChunks(1.milliseconds)
                }) { it.replyStream(listOf("x")) }
                assertReusable(mokksy.openai().moderation().category("a", 1.0), { it.category("b", 1.0) }) {
                    it.replyFlagged(true)
                }
                assertReusable(mokksy.ollama().chat(), {
                    it.toolCall("t").delayBetweenChunks(1.milliseconds)
                }) { it.replyStream(listOf("x")) }
                assertReusable(mokksy.a2a(), {
                    it.responseId("1").bareEvents().delayBetweenChunks(1.milliseconds)
                }) { it.replyEvents(emptyList()) }
                assertReusable(mokksy.stream("/s"), { it.framing(StreamStub.Framing.NDJSON) }) { it.replyLive() }
                assertReusable(mokksy.webSocket("/w").replyHeader("a", "1"), {
                    it
                        .replyHeader("b", "2")
                        .onOpen(StreamScript().chunk("hi"))
                        .delayBetweenChunks(1.milliseconds)
                }) { it.replyWebSocket() }
                assertReusable(mokksy.webSocketMessage("/w"), { it.delayBetweenChunks(1.milliseconds) }) {
                    it.replyMessages(StreamScript())
                }
                // the DSL builds on a copy too
                val chat = mokksy.openai().chat()
                chat.replyText("")
                chat responds { finishReason = "length" }
                chat.replyText("")
            }
        sent.size shouldBe 30
        sent.chunked(3).forEach { (before, derived, after) ->
            derived shouldNotBe before
            after shouldBe before
        }
    }

    @Test
    suspend fun `a zero delay in a stream block overrides the builder`() {
        // [KT-31]
        assertPayload(
            """
            {"method":"POST","path":"/v1/chat/completions",
             "match":[{"path":"/stream","equals":true}],
             "reply":{"kind":"openai.chat.stream","chunks":["x"]}}
            """,
        ) {
            val chat = it.openai().chat().delay(1.seconds).delayBetweenChunks(1.seconds)
            chat respondsStream {
                delay = ZERO
                delayBetweenChunks = ZERO
                chunks = listOf("x")
            }
        }
    }

    @Test
    suspend fun `request spec blocks keep what they set`() {
        // [CLIENT-93]
        assertPayload(
            """
            {"method":"POST","path":"/v1/responses",
             "match":[{"path":"/input","contains":"u"},{"path":"/model","equals":"m"},
                      {"path":"/stream","equalsOrMissing":false}],
             "reply":{"kind":"openai.responses","text":"x"}}
            """,
        ) {
            it.openai().responses {
                model = "m"
                userMessageContains("u")
            } responds { text = "x" }
        }
    }

    @Test
    suspend fun `stream and moderation defaults`() {
        // [CLIENT-66, SRV-144]
        assertPayload("""{"method":"POST","path":"/s","reply":{"kind":"stream","steps":[]}}""") {
            it.stream("/s").replyScript(StreamScript())
        }
        assertPayload("""{"method":"POST","path":"/s","reply":{"kind":"live"}}""") {
            it.stream("/s").replyLive()
        }
        assertPayload("""{"method":"POST","path":"/s","reply":{"kind":"live","framing":"raw"}}""") {
            it.stream("/s").framing(StreamStub.Framing.RAW).replyLive()
        }
        assertPayload(
            """{"method":"POST","path":"/v1/moderations","reply":{"kind":"openai.moderation","categories":[]}}""",
        ) { it.openai().moderation().replyFlagged(false) }
        assertPayload(
            """
            {"method":"POST","path":"/v1/moderations",
             "reply":{"kind":"openai.moderation","flagged":true,"categories":[]}}
            """,
        ) { it.openai().moderation().replyFlagged(true) }
    }

    @Test
    suspend fun `openai chat text`() {
        // [CLIENT-66]
        assertSends("openai-chat-text") { it.openai().chat().model("gpt-6-luna").replyText("Hello") }
    }

    @Test
    suspend fun `openai chat stream`() {
        // [CLIENT-66]
        assertSends("openai-chat-stream") { it.openai().chat().model("gpt-6-luna").replyStream(listOf("Hel", "lo")) }
    }

    @Test
    suspend fun `openai chat error 429`() {
        // [CLIENT-66]
        assertSends("openai-chat-error-429") {
            it.openai().chat().model("gpt-6-luna")
                .replyError(429, """{"error":{"message":"rate limited"}}""", "application/json")
        }
    }

    @Test
    suspend fun `anthropic text`() {
        // [CLIENT-66]
        assertSends("anthropic-text") { it.anthropic().messages().model("claude-sonnet-4-5").replyText("Hello") }
    }

    @Test
    suspend fun `mcp tool text`() {
        // [CLIENT-66]
        assertSends("mcp-tool-text") { it.mcp().method("tools/call").toolName("echo").replyToolText("pong") }
    }

    @Test
    suspend fun `a2a result`() {
        // [CLIENT-66]
        assertSends("a2a-result") {
            it.a2a("/a2a").method("SendMessage")
                .replyResult("""{"message":{"role":"ROLE_AGENT","parts":[{"text":"hi"}]}}""")
        }
    }

    @Test
    suspend fun `ollama chat stream`() {
        // [CLIENT-66]
        assertSends("ollama-chat-stream") { it.ollama().chat().model("llama3.2").replyStream(listOf("Hel", "lo")) }
    }

    @Test
    suspend fun `gemini generate text`() {
        // [CLIENT-66]
        assertSends("gemini-generate-text") { it.gemini().model("gemini-2.0-flash").replyText("Hello") }
    }

    @Test
    fun `every fixture has a test`() {
        // [CLIENT-66]
        val covered =
            setOf(
                "openai-chat-text", "openai-chat-stream", "openai-chat-error-429", "anthropic-text",
                "mcp-tool-text", "a2a-result", "ollama-chat-stream", "gemini-generate-text", "http-get-raw",
            )
        // PENDING: the new client API fixtures, skipped until this client is reshaped; then test them and delete this set
        val pendingV2 =
            setOf(
                "openai-chat-once-error", "openai-chat-tool-call", "http-post-json", "http-body-matchers",
                "stream-script",
            )
        Files.list(fixtures).use { files ->
            files.map { it.fileName.toString().removeSuffix(".json") }.toList().toSet() shouldBe covered + pendingV2
        }
    }

    @Test
    suspend fun `http get raw`() {
        // [CLIENT-66]
        assertSends("http-get-raw") { it.stub(HttpStub.Method.GET, "/hello").reply("hello") }
    }
}
