package dev.mokksy.client.kt

import dev.mokksy.client.kt.openai.responds
import com.openai.errors.BadRequestException
import com.openai.models.embeddings.EmbeddingCreateParams
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.comparables.shouldBeGreaterThan
import io.kotest.matchers.comparables.shouldBeGreaterThanOrEqualTo
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.measureTimedValue

// Ported from ai-mocks-openai EmbeddingsOpenaiTest
internal class EmbeddingsTest : AbstractOpenaiTest() {
    @Test
    suspend fun `should respond to embeddings request with single string input`() {
        val inputModel = "text-embedding-3-small"
        val input = "Hello world $seedValue"
        mokksy.openai().embeddings().model(inputModel).inputContains(input) responds {
            delay = 200.milliseconds
            embeddings(listOf(0.1f, 0.2f, 0.3f))
        }
        val params =
            EmbeddingCreateParams.builder().model(inputModel).input(EmbeddingCreateParams.Input.ofString(input)).build()

        val timed = measureTimedValue { client.embeddings().create(params) }

        timed.duration shouldBeGreaterThanOrEqualTo 200.milliseconds
        timed.value.model() shouldBe inputModel
        timed.value.data() shouldHaveSize 1
        timed.value.data().first().embedding() shouldBe listOf(0.1f, 0.2f, 0.3f)
        timed.value.data().first().index() shouldBe 0
    }

    @Test
    suspend fun `should respond to embeddings request with list of strings`() {
        val inputModel = "text-embedding-3-small"
        val inputs = listOf("Hello", "world", "$seedValue")
        mokksy.openai().embeddings().model(inputModel).inputContains("$seedValue") responds {
            delay = 100.milliseconds
            embeddings(listOf(0.1f, 0.2f, 0.3f), listOf(0.4f, 0.5f, 0.6f))
        }
        val params =
            EmbeddingCreateParams
                .builder()
                .model(inputModel)
                .input(EmbeddingCreateParams.Input.ofArrayOfStrings(inputs))
                .build()

        val timed = measureTimedValue { client.embeddings().create(params) }

        timed.duration shouldBeGreaterThanOrEqualTo 100.milliseconds
        timed.value.data() shouldHaveSize 2
        timed.value.data()[0].embedding() shouldBe listOf(0.1f, 0.2f, 0.3f)
        timed.value.data()[1].embedding() shouldBe listOf(0.4f, 0.5f, 0.6f)
        timed.value.data()[1].index() shouldBe 1
    }

    @Test
    suspend fun `should respond with unexpected error for embeddings`() {
        mokksy.openai().embeddings().model(modelName).inputContains("boom") respondsError {
            body = "Kaboom!"
            contentType = "text/plain"
            status = 400
            delay = 200.milliseconds
        }
        val params =
            EmbeddingCreateParams.builder().model(modelName).input(EmbeddingCreateParams.Input.ofString("boom")).build()

        val timed = measureTimedValue { shouldThrow<BadRequestException> { client.embeddings().create(params) } }

        timed.duration shouldBeGreaterThan 200.milliseconds
        timed.value.statusCode() shouldBe 400
    }
}
