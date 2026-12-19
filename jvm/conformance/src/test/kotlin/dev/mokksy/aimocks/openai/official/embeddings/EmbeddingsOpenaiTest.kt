package dev.mokksy.aimocks.openai.official.embeddings

import com.openai.errors.BadRequestException
import com.openai.models.embeddings.EmbeddingCreateParams
import dev.mokksy.aimocks.openai.official.AbstractOpenaiTest
import dev.mokksy.aimocks.openai.openai
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.comparables.shouldBeGreaterThan
import io.kotest.matchers.comparables.shouldBeGreaterThanOrEqualTo
import io.kotest.matchers.shouldBe
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import kotlin.test.Test
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.measureTimedValue

internal class EmbeddingsOpenaiTest : AbstractOpenaiTest() {
    @Test
    fun `Should respond to embeddings request with single string input`() {
        val inputModel = "text-embedding-3-small"
        val input = "Hello world $seedValue"
        openai.embeddings {
            model = inputModel
            inputContains(input)
            stringInput(input)
        } responds {
            delay = 200.milliseconds
            embeddings(
                listOf(0.1f, 0.2f, 0.3f),
            )
        }
        val params =
            EmbeddingCreateParams
                .builder()
                .model(inputModel)
                .input(EmbeddingCreateParams.Input.ofString(input))
                .build()

        val timedValue =
            measureTimedValue {
                client
                    .embeddings()
                    .create(params)
            }

        timedValue.duration shouldBeGreaterThanOrEqualTo 200.milliseconds
        val result = timedValue.value

        result.modelOrThrow() shouldBe "text-embedding-3-small"
        result.dataOrThrow() shouldHaveSize 1
        val embedding = result.dataOrThrow().first()
        embedding.embeddingOrThrow() shouldBe listOf(0.1f, 0.2f, 0.3f)
        embedding.indexOrThrow() shouldBe 0
    }

    @Test
    fun `Should respond to embeddings request with list of strings`() {
        val inputModel = "text-embedding-3-small"
        val inputs = listOf("Hello", "world", "$seedValue")
        openai.embeddings {
            model = inputModel
            stringListInput(inputs)
        } responds {
            delay = 100.milliseconds
            embeddings(
                listOf(0.1f, 0.2f, 0.3f),
                listOf(0.4f, 0.5f, 0.6f),
            )
        }

        val params =
            EmbeddingCreateParams
                .builder()
                .model(inputModel)
                .input(EmbeddingCreateParams.Input.ofArrayOfStrings(inputs))
                .build()

        val timedValue =
            measureTimedValue {
                client
                    .embeddings()
                    .create(params)
            }

        timedValue.duration shouldBeGreaterThanOrEqualTo 100.milliseconds
        val result = timedValue.value

        result.modelOrThrow() shouldBe inputModel
        result.dataOrThrow() shouldHaveSize 2
        result.dataOrThrow()[0].embeddingOrThrow() shouldBe listOf(0.1f, 0.2f, 0.3f)
        result.dataOrThrow()[0].indexOrThrow() shouldBe 0
        result.dataOrThrow()[1].embeddingOrThrow() shouldBe listOf(0.4f, 0.5f, 0.6f)
        result.dataOrThrow()[1].indexOrThrow() shouldBe 1
    }

    @Test
    fun `Should respond with unexpected error for embeddings`() {
        openai
            .embeddings {
                model = modelName
                stringInput("boom")
            }.respondsError(String::class) {
                body = "Kaboom!"
                contentType = ContentType.Text.Plain
                httpStatus = HttpStatusCode.BadRequest
                delay = 200.milliseconds
            }

        val params =
            EmbeddingCreateParams
                .builder()
                .model(modelName)
                .input(EmbeddingCreateParams.Input.ofString("boom"))
                .build()

        val timedValue =
            measureTimedValue {
                shouldThrow<BadRequestException> {
                    client
                        .embeddings()
                        .create(params)
                }
            }

        timedValue.duration shouldBeGreaterThan 200.milliseconds
        val exception = timedValue.value
        exception.statusCode() shouldBe HttpStatusCode.BadRequest.value
    }

}
