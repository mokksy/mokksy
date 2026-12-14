package dev.mokksy.kotlin.client

import dev.mokksy.kotlin.client.openai.responds
import com.openai.client.okhttp.OpenAIOkHttpClient
import com.openai.errors.NotFoundException
import com.openai.models.embeddings.EmbeddingCreateParams
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.string.shouldContain
import org.junit.jupiter.api.Test
import kotlin.random.Random

internal class EmbeddingsNegativeTest {
    @Test
    suspend fun `should respond 404 to embeddings request when input not matched`() {
        // [CLIENT-27]
        // Unmatched requests would fail verifyNoUnexpectedRequests on the shared server, so this test owns one.
        MokksyServer.start().use { server ->
            server.openai().embeddings().model("text-embedding-3-small").inputContains("Hello2") responds {
                embeddings(listOf(0.1f, 0.2f, 0.3f))
            }
            val client = OpenAIOkHttpClient.builder().apiKey("dummy").baseUrl("${server.baseUrl()}/v1").build()
            val params =
                EmbeddingCreateParams.builder().model("text-embedding-3-small")
                    .input(EmbeddingCreateParams.Input.ofString("Hello world ${Random.nextInt(1, 100500)}")).build()

            shouldThrow<NotFoundException> { client.embeddings().create(params) }.message shouldContain "404:"
        }
    }
}
