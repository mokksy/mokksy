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
import io.kotest.assertions.assertSoftly
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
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
    suspend fun `should send a message id and take chunks or a flow, not both`() {
        // [CLIENT-101, SRV-85, GEMINI-1]
        val modelId = "gemini-${UUID.randomUUID()}"
        val stub = mokksy.gemini.generateContent { model = modelId }
        shouldThrow<IllegalArgumentException> {
            stub replyStream {
                chunks = emptyList()
                responseFlow = flowOf("ignored")
            }
        }
        stub reply {
            text = "hi"
            messageId = "m1"
        }

        client().generate(modelId).responseId() shouldBe Optional.of("m1")
    }

    @Test
    suspend fun `should preserve the finish reason when stream collection fails`() {
        // [KT-32, GEMINI-1]
        val modelId = "gemini-${UUID.randomUUID()}"
        val stub = mokksy.gemini.generateContent { model = modelId }
        shouldThrow<IllegalStateException> {
            stub replyStream {
                finishReason = "MAX_TOKENS"
                responseFlow = flow { error("collection failed") }
            }
        }
        stub replyStream { responseFlow = flowOf("hello") }

        val responses = client().stream(modelId)
        responses.joinToString("") { it.text().orEmpty() } shouldBe "hello"
        val candidate = responses.last().candidates().orElseThrow().single()
        candidate.finishReason().orElseThrow().knownEnum() shouldBe FinishReason.Known.STOP
    }

    @Test
    suspend fun `should stub by model on v1 routes`() {
        // [CLIENT-27, CLIENT-28, GEMINI-1]
        val modelId = "gemini-${UUID.randomUUID()}"
        val text = mokksy.gemini.generateContent { model = modelId; userMessageContains("hi") }.replyText("ahoy")
        val stream = mokksy.gemini.generateContent {
            model = modelId
            userMessageContains("hi")
        }.replyStream(listOf("he", "llo"))
        val client = client()

        val response = client.generate(modelId)
        val chunks = client.stream(modelId).joinToString("") { it.text().orEmpty() }

        assertSoftly {
            response.text() shouldBe "ahoy"
            response.modelVersion() shouldBe Optional.of(modelId)
            chunks shouldBe "hello"
        }
        text.matchCount() shouldBe 1
        stream.matchCount() shouldBe 1
    }

    @Test
    suspend fun `should return function calls in both reply types`() {
        // [GEMINI-1, GEMINI-4]
        val modelId = "gemini-${UUID.randomUUID()}"
        mokksy.gemini.generateContent { model = modelId } reply { toolCall("weather", mapOf("city" to "Tallinn")) }
        mokksy.gemini.generateContent { model = modelId }.replyStream(listOf("checking")) {
            toolCall("weather", mapOf("city" to "Tallinn"))
        }
        val client = client()

        val reply = listOf(client.generate(modelId)).functionCalls()
        val streamed = client.stream(modelId).functionCalls()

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
        val modelId = "gemini-${UUID.randomUUID()}"
        mokksy.gemini.generateContent("v1beta") { model = modelId }.replyText("v1beta")

        client("v1beta").generate(modelId).text() shouldBe "v1beta"
        shouldThrow<ClientException> { client().generate(modelId) }
        mokksy.unmatchedRequests().map { it.path } shouldContain "/v1/models/$modelId:generateContent"
        mokksy.reset()
    }

    @Test
    suspend fun `should let replyError win against an equally specific reply`() {
        // [CLIENT-36, GEMINI-1, CLIENT-23]
        val modelId = "gemini-${UUID.randomUUID()}"
        mokksy.gemini.generateContent { model = modelId }.replyText("fine")
        mokksy
            .gemini.generateContent { model = modelId }
            .replyError(500) { message = "boom" }

        shouldThrow<ServerException> { client().generate(modelId) }.message shouldContain "boom"
        shouldThrow<ServerException> { client().models.generateContentStream(modelId, "hi", null) }
    }

    @Test
    suspend fun `should route function results and reply with usage, safety, parts and a token count`() {
        // [GEMINI-1, GEMINI-10, GEMINI-6, GEMINI-8, GEMINI-2]
        val modelId = "gemini-${UUID.randomUUID()}"
        val vertex = mokksy.gemini.vertex("p", "l")
        vertex
            .generateContent {
                model = modelId
                toolResult("weather")
                toolResultContains("sunny")
            }.reply {
                usage = mapOf("thoughtsTokenCount" to 7L)
                safetyRating("HARM_CATEGORY_HARASSMENT", "HIGH")
                part(mapOf("text" to "sunny"))
            }
        vertex.countTokens { model = modelId }.reply(12, 4)
        val result =
            Content
                .builder()
                .role("user")
                .parts(Part.fromFunctionResponse("weather", mapOf("sky" to "sunny")))
                .build()
        val client = vertexClient()

        val response = client.models.generateContent(modelId, result, null)
        val count = client.models.countTokens(modelId, "hi", null)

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
        // [GEMINI-10, GEMINI-7, CLIENT-120]
        val modelId = "gemini-${UUID.randomUUID()}"
        mokksy.gemini.generateContent { model = modelId } reply { blockReason = "SAFETY" }
        mokksy.gemini.generateContent { model = modelId } replyStream { blockReason = "SAFETY" }
        val client = client()

        val responses = client.stream(modelId) + client.generate(modelId)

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
        val variants = listOf(mokksy.gemini to client(), mokksy.gemini.vertex("p", "l") to vertexClient())
        val config =
            EmbedContentConfig
                .builder()
                .taskType("RETRIEVAL_QUERY")
                .outputDimensionality(2)
                .build()
        for ((stubs, client) in variants) {
            for (inputs in 1..2) {
                val modelId = "gemini-embedding-001-${UUID.randomUUID()}"
                stubs.embedContent {
                    model = modelId
                    taskType = "RETRIEVAL_QUERY"
                    outputDimensionality = 2
                    inputContains("first")
                }
                    .replyEmbeddings(vectors[0], *vectors.copyOfRange(1, inputs))

                val response = client.models.embedContent(modelId, listOf("first", "second").take(inputs), config)

                response.embeddings().get().size shouldBe inputs
            }
        }
    }

    @Test
    suspend fun `should let an embed error beat a reply with the same filters`() {
        // [GEMINI-11]
        val variants = listOf(mokksy.gemini to client(), mokksy.gemini.vertex("p", "l") to vertexClient())
        val config = EmbedContentConfig.builder().taskType("RETRIEVAL_QUERY").build()
        for ((stubs, client) in variants) {
            val modelId = "gemini-embedding-001-${UUID.randomUUID()}"
            stubs.embedContent { model = modelId; taskType = "RETRIEVAL_QUERY" }.replyEmbeddings(floatArrayOf(1f))
            stubs.embedContent { model = modelId; taskType = "RETRIEVAL_QUERY" }
                .replyError(400) { message = "nope" }

            shouldThrow<ClientException> { client.models.embedContent(modelId, "hi", config) }
        }
    }

    @Test
    suspend fun `should match embed input text, not the request metadata`() {
        // [GEMINI-11]
        val modelId = "gemini-embedding-001-${UUID.randomUUID()}"
        mokksy.gemini.embedContent { model = modelId }.replyEmbeddings(floatArrayOf(0f))
        mokksy.gemini.embedContent { model = modelId; inputContains("user") }.replyEmbeddings(floatArrayOf(1f))
        val client = client()

        fun embed(text: String) =
            client.models.embedContent(modelId, text, null)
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
