package dev.mokksy.kotlin.client

import com.google.genai.Client
import com.google.genai.errors.ClientException
import com.google.genai.errors.ServerException
import com.google.genai.types.FunctionCall
import com.google.genai.types.GenerateContentResponse
import com.google.genai.types.HttpOptions
import io.kotest.assertions.assertSoftly
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import org.junit.jupiter.api.Test
import java.util.Optional
import java.util.UUID

/** Drives the stubs with the official Google Gen AI SDK, so the routes are the ones the SDK calls. */
internal class GeminiTest : ScopedMokksyTest() {
    private fun client(apiVersion: String? = null): Client {
        val options = HttpOptions.builder().baseUrl(mokksy.baseUrl())
        if (apiVersion != null) options.apiVersion(apiVersion)
        return Client.builder().apiKey("dummy").vertexAI(false).httpOptions(options.build()).build()
    }

    private fun Client.generate(model: String): GenerateContentResponse = models.generateContent(model, "hi", null)

    private fun Client.stream(model: String): List<GenerateContentResponse> =
        models.generateContentStream(model, "hi", null).use { it.toList() }

    private fun List<GenerateContentResponse>.functionCalls(): List<FunctionCall> =
        flatMap { it.functionCalls().orEmpty() }

    @Test
    suspend fun `should stub by model on v1 routes`() {
        // [CLIENT-27, CLIENT-28, CLIENT-29]
        val model = "gemini-${UUID.randomUUID()}"
        val text = mokksy.gemini().model(model).userMessageContains("hi").replyText("ahoy")
        val stream = mokksy.gemini().model(model).userMessageContains("hi").replyStream(listOf("he", "llo"))
        val client = client()

        val response = client.generate(model)
        val chunks = client.stream(model).joinToString("") { it.text().orEmpty() }

        assertSoftly {
            response.text() shouldBe "ahoy"
            response.modelVersion() shouldBe Optional.of(model)
            chunks shouldBe "hello"
        }
        text.matchCount() shouldBe 1
        stream.matchCount() shouldBe 1
    }

    @Test
    suspend fun `should return function calls in both reply types`() {
        // [CLIENT-29, SRV-78]
        val model = "gemini-${UUID.randomUUID()}"
        mokksy.gemini().model(model).toolCall("weather", """{"city":"Tallinn"}""").replyToolCalls()
        mokksy.gemini().model(model).toolCall("weather", """{"city":"Tallinn"}""").replyStream(listOf("checking"))
        val client = client()

        val reply = listOf(client.generate(model)).functionCalls()
        val streamed = client.stream(model).functionCalls()

        listOf(reply, streamed).forEach { calls ->
            assertSoftly(calls.single()) {
                name() shouldBe Optional.of("weather")
                args() shouldBe Optional.of(mapOf("city" to "Tallinn"))
            }
        }
    }

    @Test
    suspend fun `should honor an explicit api version`() {
        // [CLIENT-27, CLIENT-29]
        val model = "gemini-${UUID.randomUUID()}"
        mokksy.gemini().model(model, "v1beta").replyText("v1beta")

        client("v1beta").generate(model).text() shouldBe "v1beta"
        shouldThrow<ClientException> { client().generate(model) }
        mokksy.unmatchedRequests() shouldContain "/v1/models/$model:generateContent"
        mokksy.reset()
    }

    @Test
    suspend fun `should keep concrete paths`() {
        // [CLIENT-27, CLIENT-29]
        val model = "gemini-${UUID.randomUUID()}"
        mokksy.gemini().generate("/v1/models/$model:generateContent").replyText("explicit")

        client().generate(model).text() shouldBe "explicit"
    }

    @Test
    suspend fun `should let replyError win against an equally specific reply`() {
        // [CLIENT-36, CLIENT-29, CLIENT-23]
        val model = "gemini-${UUID.randomUUID()}"
        mokksy.gemini().model(model).replyText("fine")
        mokksy
            .gemini()
            .model(model)
            .replyError(500, """{"error":{"code":500,"message":"boom","status":"INTERNAL"}}""", "application/json")

        shouldThrow<ServerException> { client().generate(model) }.message shouldContain "boom"
    }
}
