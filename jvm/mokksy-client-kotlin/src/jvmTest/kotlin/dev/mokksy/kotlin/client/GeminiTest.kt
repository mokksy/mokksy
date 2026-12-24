package dev.mokksy.kotlin.client

import com.google.auth.oauth2.AccessToken
import com.google.auth.oauth2.GoogleCredentials
import com.google.genai.Client
import com.google.genai.errors.ClientException
import com.google.genai.errors.ServerException
import com.google.genai.types.Content
import com.google.genai.types.EmbedContentConfig
import com.google.genai.types.FinishReason
import com.google.genai.types.FunctionCall
import com.google.genai.types.GenerateContentResponse
import com.google.genai.types.HttpOptions
import com.google.genai.types.Part
import dev.mokksy.kotlin.client.gemini.responds
import dev.mokksy.kotlin.client.gemini.respondsStream
import io.kotest.assertions.assertSoftly
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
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
    suspend fun `should refuse a message id in the DSL`() {
        // [CLIENT-28]
        val stub = mokksy.gemini().model("gemini-${UUID.randomUUID()}")

        shouldThrow<IllegalArgumentException> { stub responds { messageId = "m1" } }
        shouldThrow<IllegalArgumentException> { stub respondsStream { messageId = "m1" } }
    }

    @Test
    suspend fun `should reject a stream with no chunks or flow`() {
        // [KT-30]
        val stub = mokksy.gemini().model("gemini-${UUID.randomUUID()}")

        shouldThrow<IllegalArgumentException> { stub respondsStream {} }
    }

    @Test
    suspend fun `should prefer explicit empty chunks to a flow`() {
        // [KT-30, GEMINI-1]
        val model = "gemini-${UUID.randomUUID()}"
        mokksy.gemini().model(model) respondsStream {
            chunks = emptyList()
            responseFlow = flowOf("ignored")
        }

        client().stream(model).joinToString("") { it.text().orEmpty() } shouldBe ""
    }

    @Test
    suspend fun `should preserve the finish reason when stream collection fails`() {
        // [KT-32, GEMINI-1]
        val model = "gemini-${UUID.randomUUID()}"
        val stub = mokksy.gemini().model(model)
        shouldThrow<IllegalStateException> {
            stub respondsStream {
                finishReason = "MAX_TOKENS"
                responseFlow = flow { error("collection failed") }
            }
        }
        stub respondsStream { responseFlow = flowOf("hello") }

        val responses = client().stream(model)
        responses.joinToString("") { it.text().orEmpty() } shouldBe "hello"
        val candidate = responses.last().candidates().orElseThrow().single()
        candidate.finishReason().orElseThrow().knownEnum() shouldBe FinishReason.Known.STOP
    }

    @Test
    suspend fun `should stub by model on v1 routes`() {
        // [CLIENT-27, CLIENT-28, GEMINI-1]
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
        // [GEMINI-1, GEMINI-4]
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
        // [CLIENT-27, GEMINI-1]
        val model = "gemini-${UUID.randomUUID()}"
        mokksy.gemini().model(model, "v1beta").replyText("v1beta")

        client("v1beta").generate(model).text() shouldBe "v1beta"
        shouldThrow<ClientException> { client().generate(model) }
        mokksy.unmatchedRequests().map { it.path } shouldContain "/v1/models/$model:generateContent"
        mokksy.reset()
    }

    @Test
    suspend fun `should keep concrete paths`() {
        // [CLIENT-27, GEMINI-1]
        val model = "gemini-${UUID.randomUUID()}"
        mokksy.gemini().generate("/v1/models/$model:generateContent").replyText("explicit")

        client().generate(model).text() shouldBe "explicit"
    }

    @Test
    suspend fun `should let replyError win against an equally specific reply`() {
        // [CLIENT-36, GEMINI-1, CLIENT-23]
        val model = "gemini-${UUID.randomUUID()}"
        mokksy.gemini().model(model).replyText("fine")
        mokksy
            .gemini()
            .model(model)
            .replyError(500, """{"error":{"code":500,"message":"boom","status":"INTERNAL"}}""", "application/json")

        shouldThrow<ServerException> { client().generate(model) }.message shouldContain "boom"
        shouldThrow<ServerException> { client().models.generateContentStream(model, "hi", null) }
    }

    @Test
    suspend fun `should route function results and reply with usage, safety, parts and a token count`() {
        // [GEMINI-1, GEMINI-10, GEMINI-6, GEMINI-8, GEMINI-2]
        val model = "gemini-${UUID.randomUUID()}"
        val vertex = mokksy.gemini().vertex("p", "l")
        vertex
            .model(model)
            .toolResult("weather")
            .toolResultContains("sunny")
            .usage(buildJsonObject { put("thoughtsTokenCount", 7) })
            .safetyRating("HARM_CATEGORY_HARASSMENT", "HIGH")
            .part("""{"text":"sunny"}""")
            .replyParts()
        vertex.model(model).replyTokenCount(totalTokens = 12, cachedContentTokenCount = 4)
        val result =
            Content
                .builder()
                .role("user")
                .parts(Part.fromFunctionResponse("weather", mapOf("sky" to "sunny")))
                .build()
        val client = vertexClient()

        val response = client.models.generateContent(model, result, null)
        val count = client.models.countTokens(model, "hi", null)

        assertSoftly {
            response.text() shouldBe "sunny"
            response.usageMetadata().get().thoughtsTokenCount() shouldBe Optional.of(7)
            response
                .candidates()
                .get()
                .single()
                .safetyRatings()
                .isPresent shouldBe true
            count.totalTokens() shouldBe Optional.of(12)
        }
    }

    @Test
    suspend fun `should block prompts in both reply types`() {
        // [GEMINI-10, GEMINI-7]
        val model = "gemini-${UUID.randomUUID()}"
        mokksy.gemini().model(model).replyBlocked("SAFETY")
        mokksy.gemini().model(model).replyBlockedStream("SAFETY")
        val client = client()

        val responses = client.stream(model) + client.generate(model)

        responses.size shouldBe 2
        responses.forEach {
            it.candidates() shouldBe Optional.empty()
            it
                .promptFeedback()
                .get()
                .blockReason()
                .isPresent shouldBe true
        }
    }

    @Test
    suspend fun `should embed content on both variants`() {
        // [GEMINI-11, GEMINI-9, GEMINI-2]
        val vectors = arrayOf(floatArrayOf(0f, 0.5f), floatArrayOf(1f, 0.5f))
        val variants = listOf(mokksy.gemini() to client(), mokksy.gemini().vertex("p", "l") to vertexClient())
        val config =
            EmbedContentConfig
                .builder()
                .taskType("RETRIEVAL_QUERY")
                .outputDimensionality(2)
                .build()
        for ((stubs, client) in variants) {
            for (inputs in 1..2) {
                val model = "gemini-embedding-001-${UUID.randomUUID()}"
                stubs
                    .embed(model)
                    .taskType("RETRIEVAL_QUERY")
                    .outputDimensionality(2)
                    .inputContains("first")
                    .replyEmbeddings(vectors[0], *vectors.copyOfRange(1, inputs))

                val response = client.models.embedContent(model, listOf("first", "second").take(inputs), config)

                response.embeddings().get().size shouldBe inputs
            }
        }
    }

    @Test
    suspend fun `should let an embed error beat a reply with the same filters`() {
        // [GEMINI-11]
        val variants = listOf(mokksy.gemini() to client(), mokksy.gemini().vertex("p", "l") to vertexClient())
        val config = EmbedContentConfig.builder().taskType("RETRIEVAL_QUERY").build()
        for ((stubs, client) in variants) {
            val model = "gemini-embedding-001-${UUID.randomUUID()}"
            stubs.embed(model).taskType("RETRIEVAL_QUERY").replyEmbeddings(floatArrayOf(1f))
            stubs
                .embed(model)
                .taskType("RETRIEVAL_QUERY")
                .replyError(400, """{"error":{"code":400,"message":"nope"}}""", "application/json")

            shouldThrow<ClientException> { client.models.embedContent(model, "hi", config) }
        }
    }

    @Test
    suspend fun `should match embed input text, not the request metadata`() {
        // [GEMINI-11]
        val model = "gemini-embedding-001-${UUID.randomUUID()}"
        mokksy.gemini().embed(model).replyEmbeddings(floatArrayOf(0f))
        mokksy.gemini().embed(model).inputContains("user").replyEmbeddings(floatArrayOf(1f))
        val client = client()

        fun embed(text: String) =
            client.models
                .embedContent(model, text, null)
                .embeddings()
                .get()
                .single()
                .values()
                .get()

        // the SDK sends `role: "user"` with every input
        embed("hello") shouldBe listOf(0f)
        embed("a user") shouldBe listOf(1f)
    }

    private fun vertexClient(): Client =
        Client
            .builder()
            .vertexAI(true)
            .project("p")
            .location("l")
            .credentials(GoogleCredentials.create(AccessToken.newBuilder().setTokenValue("dummy").build()))
            .httpOptions(HttpOptions.builder().baseUrl(mokksy.baseUrl()).build())
            .build()
}
