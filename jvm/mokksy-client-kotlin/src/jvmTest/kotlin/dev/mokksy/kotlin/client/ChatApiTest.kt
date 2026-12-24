package dev.mokksy.kotlin.client

import io.kotest.assertions.assertSoftly
import io.kotest.assertions.withClue
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import kotlin.time.Duration.Companion.milliseconds

@Suppress("unused")
internal enum class ChatProvider(
    val chat: MokksyServer.() -> ChatApi<*>,
    val path: String,
    val request: String,
) {
    OPENAI_CHAT(
        { openai().chat().temperature(0.5).topP(0.9) },
        "/v1/chat/completions",
        """
            {"temperature":0.5,"top_p":0.8999999761581421,"max_completion_tokens":7,"messages":[{"role":"system","content":"Be brief"},
            {"role":"user","content":"weather?"},{"role":"tool","tool_call_id":"c","content":"sunny"}]}
        """,
    ),
    OPENAI_RESPONSES(
        { openai().responses().temperature(0.5).topP(0.9) },
        "/v1/responses",
        """
            {"temperature":0.5,"top_p":0.8999999761581421,"max_output_tokens":7,"instructions":"Be brief",
            "input":[{"role":"user","content":"weather?"},{"type":"function_call_output","call_id":"c","output":"sunny"}]}
        """,
    ),
    ANTHROPIC(
        { anthropic().messages().temperature(0.5).topP(0.9) },
        "/v1/messages",
        """
            {"temperature":0.5,"top_p":0.8999999761581421,"max_tokens":7,"system":"Be brief","messages":[{"role":"user","content":"weather?"},
            {"role":"user","content":[{"type":"tool_result","tool_use_id":"c","content":"sunny"}]}]}
        """,
    ),
    GEMINI(
        { gemini().model("m").temperature(0.5).topP(0.9) },
        "/v1/models/m:generateContent",
        """
            {"generationConfig":{"temperature":0.5,"topP":0.8999999761581421,"maxOutputTokens":7},"systemInstruction":{"parts":[{"text":"Be brief"}]},
            "contents":[{"role":"user","parts":[{"text":"weather?"},
            {"functionResponse":{"name":"f","response":{"sky":"sunny"}}}]}]}
        """,
    ),
    OLLAMA(
        { ollama().chat().temperature(0.5).topP(0.9) },
        "/api/chat",
        """
            {"stream":false,"options":{"temperature":0.5,"top_p":0.8999999761581421,"num_predict":7},"messages":[{"role":"system","content":"Be brief"},
            {"role":"user","content":"weather?"},{"role":"tool","content":"sunny"}]}
        """,
    ),
}

/** The same calls on the chat builder of every provider; the provider tests cover the replies with the official SDKs. */
internal class ChatApiTest : AbstractOpenaiTest() {
    @ParameterizedTest
    @EnumSource
    suspend fun `should match and reply with tool calls`(provider: ChatProvider) {
        // [CLIENT-68, CLIENT-24, SRV-85]
        val scope = mokksy.scope()
        val stub =
            provider
                .chat(scope)
                .maxOutputTokens(7)
                .userMessageContains("weather")
                .systemMessageContains("brief")
                .toolResultContains("sunny")
                .delayBetweenChunks(5.milliseconds)
                .toolCall("get_weather", """{"city":"Tallinn"}""", "call-1")
                .toolCall("get_time")
                .replyToolCalls()

        assertSoftly(post(scope.baseUrl() + provider.path, provider.request).body()) {
            this shouldContain "get_weather"
            this shouldContain "Tallinn"
            this shouldContain "call-1"
            this shouldContain "get_time"
        }
        // each matcher alone rejects a request that differs in its value
        listOf("0.5", "0.8999999761581421", ":7", "brief", "weather", "sunny").forEach {
            val other = provider.request.replace(it, if (it.startsWith(":")) ":8" else "0")
            withClue(it) { post(scope.baseUrl() + provider.path, other).statusCode() shouldBe 404 }
        }
        stub.matchCount() shouldBe 1
    }

    private fun post(
        url: String,
        body: String,
    ): HttpResponse<String> {
        val request =
            HttpRequest
                .newBuilder(URI.create(url))
                .header("content-type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body))
                .build()
        return HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.ofString())
    }

    @ParameterizedTest
    @EnumSource
    suspend fun `should need a tool call to reply with tool calls`(provider: ChatProvider) {
        // [CLIENT-24]
        shouldThrow<IllegalStateException> { provider.chat(mokksy).replyToolCalls() }.message shouldContain "toolCall"
    }
}
