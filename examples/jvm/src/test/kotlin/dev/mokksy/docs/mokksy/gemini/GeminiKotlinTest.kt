package dev.mokksy.docs.mokksy.gemini

import dev.mokksy.docs.mokksy.sharedMokksy
import io.kotest.matchers.string.shouldContain
import io.ktor.client.HttpClient
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test

class GeminiKotlinTest {
    private val mokksy = sharedMokksy.scope()
    private val client = HttpClient()

    @AfterEach
    fun afterEach() {
        client.close()
        mokksy.close()
    }

    private suspend fun post(
        path: String,
        body: String,
    ): String =
        client
            .post("${mokksy.baseUrl()}$path") {
                headers.append("content-type", "application/json")
                setBody(body)
            }.bodyAsText()

    @Test
    fun `token count and raw parts`() {
        // [GEMINI-8, GEMINI-10]
        runBlocking {
// snips-start: kotlin_gemini_parts
mokksy.gemini.generateContent { model = "gemini-2.0-flash" } reply {
    part(mapOf("inlineData" to mapOf("mimeType" to "image/png", "data" to "AA==")))
}
mokksy.gemini.countTokens { model = "gemini-2.0-flash" }.reply(1234)

post("/v1/models/gemini-2.0-flash:generateContent", "{}") shouldContain "image/png"
post("/v1/models/gemini-2.0-flash:countTokens", "{}") shouldContain "1234"
// snips-end: kotlin_gemini_parts
        }
    }

    @Test
    fun `embeddings`() {
        // [GEMINI-9, GEMINI-11]
        runBlocking {
// snips-start: kotlin_gemini_embeddings
mokksy.gemini.embedContent {
    model = "gemini-embedding-001"
    inputContains("Tallinn")
}.replyEmbeddings(floatArrayOf(0.25f, 0.5f))

val response = post(
    "/v1/models/gemini-embedding-001:batchEmbedContents",
    """{"requests":[{"content":{"parts":[{"text":"Tallinn"}]}}]}""",
)

response shouldContain """"values":[0.25,0.5]"""
// snips-end: kotlin_gemini_embeddings
        }
    }
}
