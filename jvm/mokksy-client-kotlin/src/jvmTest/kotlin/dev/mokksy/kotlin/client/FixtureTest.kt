package dev.mokksy.kotlin.client

import com.sun.net.httpserver.HttpServer
import io.kotest.assertions.json.shouldEqualJson
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import java.net.InetSocketAddress
import java.nio.file.Files
import java.nio.file.Path
import kotlin.time.Duration.Companion.milliseconds

/** The stub payloads must equal the minimal ones of `rust/crates/mokksy-client/fixtures`. */
internal class FixtureTest {
    @Test
    fun `script preserves negative delays for server validation`() {
        // [CLIENT-66, SRV-144]
        val script = StreamScript().chunk("a", (-1).milliseconds).chunk("b")
        script.steps.toString() shouldEqualJson
            """[{"action":"chunk","data":"a","delayMs":-1},{"action":"chunk","data":"b"}]"""
    }

    private val fixtures = Path.of("../../rust/crates/mokksy-client/fixtures")

    private suspend fun assertSends(
        fixture: String,
        call: suspend (MokksyServer) -> Unit,
    ) {
        assertPayload(Files.readString(fixtures.resolve("$fixture.json")), call)
    }

    private suspend fun assertPayload(expected: String, call: suspend (MokksyServer) -> Unit) {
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
        sent.size shouldBe 1
        sent.single() shouldEqualJson expected
    }

    @Test
    suspend fun `stream and moderation defaults`() {
        // [CLIENT-66, SRV-144]
        assertPayload("""{"method":"POST","path":"/s","respond":{"kind":"stream","steps":[]}}""") {
            it.stream("/s").replyScript(StreamScript())
        }
        assertPayload("""{"method":"POST","path":"/s","respond":{"kind":"live"}}""") {
            it.stream("/s").replyLive()
        }
        assertPayload("""{"method":"POST","path":"/s","respond":{"kind":"live","framing":"raw"}}""") {
            it.stream("/s").framing(StreamStub.Framing.RAW).replyLive()
        }
        assertPayload(
            """{"method":"POST","path":"/v1/moderations","respond":{"kind":"openai.moderation","categories":[]}}""",
        ) { it.openai().moderation().replyFlagged(false) }
        assertPayload(
            """
            {"method":"POST","path":"/v1/moderations",
             "respond":{"kind":"openai.moderation","flagged":true,"categories":[]}}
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
        Files.list(fixtures).use { files ->
            files.map { it.fileName.toString().removeSuffix(".json") }.toList().toSet() shouldBe covered
        }
    }

    @Test
    suspend fun `http get raw`() {
        // [CLIENT-66]
        assertSends("http-get-raw") { it.stub(HttpStub.Method.GET, "/hello").reply("hello") }
    }
}
