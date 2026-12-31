package dev.mokksy.kotlin.client

import com.openai.models.embeddings.EmbeddingCreateParams
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.comparables.shouldBeGreaterThanOrEqualTo
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.measureTimedValue

// Ported from ai-mocks-openai EmbeddingsOpenaiTest
internal class EmbeddingsTest : AbstractOpenaiTest() {
    @Test
    suspend fun `should respond to embeddings request with single string input`() {
        // [CLIENT-27]
        val inputModel = "text-embedding-3-small"
        val input = "Hello world $seedValue"
        mokksy.openai.embeddings {
            model = inputModel
            inputContains(input)
        }.replyEmbeddings(floatArrayOf(0.1f, 0.2f, 0.3f)) { delay = 200.milliseconds }
        val params =
            EmbeddingCreateParams.builder().model(inputModel).input(EmbeddingCreateParams.Input.ofString(input)).build()

        val timed = measureTimedValue { client.embeddings().create(params) }

        timed.duration shouldBeGreaterThanOrEqualTo 200.milliseconds
        timed.value.modelOrThrow() shouldBe inputModel
        timed.value.dataOrThrow() shouldHaveSize 1
        timed.value.dataOrThrow().first().embeddingOrThrow() shouldBe listOf(0.1f, 0.2f, 0.3f)
        timed.value.dataOrThrow().first().indexOrThrow() shouldBe 0
    }

    @Test
    suspend fun `should respond to embeddings request with list of strings`() {
        // [CLIENT-27]
        val inputModel = "text-embedding-3-small"
        val inputs = listOf("Hello", "world", "$seedValue")
        mokksy.openai.embeddings {
            model = inputModel
            inputContains("$seedValue")
        }.replyEmbeddings(floatArrayOf(0.1f, 0.2f, 0.3f), floatArrayOf(0.4f, 0.5f, 0.6f)) { delay = 100.milliseconds }
        val params =
            EmbeddingCreateParams
                .builder()
                .model(inputModel)
                .input(EmbeddingCreateParams.Input.ofArrayOfStrings(inputs))
                .build()

        val timed = measureTimedValue { client.embeddings().create(params) }

        timed.duration shouldBeGreaterThanOrEqualTo 100.milliseconds
        timed.value.dataOrThrow() shouldHaveSize 2
        timed.value.dataOrThrow()[0].embeddingOrThrow() shouldBe listOf(0.1f, 0.2f, 0.3f)
        timed.value.dataOrThrow()[1].embeddingOrThrow() shouldBe listOf(0.4f, 0.5f, 0.6f)
        timed.value.dataOrThrow()[1].indexOrThrow() shouldBe 1
    }
}
