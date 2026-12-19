package dev.mokksy.aimocks.openai.official.moderations

import com.openai.errors.BadRequestException
import com.openai.models.moderations.ModerationCreateParams
import dev.mokksy.aimocks.openai.model.moderation.InputType
import dev.mokksy.aimocks.openai.model.moderation.InputType.TEXT
import dev.mokksy.aimocks.openai.model.moderation.ModerationCategory
import dev.mokksy.aimocks.openai.official.AbstractOpenaiTest
import dev.mokksy.aimocks.openai.openai
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.comparables.shouldBeGreaterThan
import io.kotest.matchers.comparables.shouldBeGreaterThanOrEqualTo
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import kotlin.test.Test
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.measureTimedValue

internal class ModerationOpenaiTest : AbstractOpenaiTest() {
    @Test
    @Suppress("LongMethod")
    fun `Should respond to Moderation`() {
        val inputModel = "omni-moderation-latest"
        val inputText = "Hello world, this is a test"
        openai.moderation {
            model = inputModel
            inputContains("Hello world")
        } responds {
            // simple flagged result
            flagged = true
            delay = 200.milliseconds
            category(name = "harassment", score = 0.1, inputTypes = listOf(TEXT))
            category(
                name = ModerationCategory.SEXUAL,
                score = 0.2,
                inputTypes =
                    listOf(
                        TEXT,
                        InputType.IMAGE,
                    ),
            )
        }

        val params =
            ModerationCreateParams
                .builder()
                .model(inputModel)
                .input(inputText)
                .build()

        val timedValue =
            measureTimedValue {
                client
                    .moderations()
                    .create(params)
            }

        timedValue.duration shouldBeGreaterThanOrEqualTo 200.milliseconds
        val result = timedValue.value

        result.modelOrThrow() shouldBe inputModel
        result.resultsOrThrow() shouldHaveSize 1
        val res = result.resultsOrThrow().first()
        res.flaggedOrThrow().shouldBeTrue()

        // Verify ModerationResult fields: categories, scores, applied input types
        res.categoriesOrThrow() shouldNotBeNull {
            harassmentOrThrow() shouldBe true
            harassmentThreateningOrThrow() shouldBe false
            sexualOrThrow() shouldBe true
            hateOrThrow() shouldBe false
            hateThreateningOrThrow() shouldBe false
            illicitOrThrow() shouldBe false
            illicitViolentOrThrow() shouldBe false
            selfHarmIntentOrThrow() shouldBe false
            selfHarmInstructionsOrThrow() shouldBe false
            selfHarmOrThrow() shouldBe false
            sexualMinorsOrThrow() shouldBe false
            violenceOrThrow() shouldBe false
            violenceGraphicOrThrow() shouldBe false
        }

        res.categoryScoresOrThrow() shouldNotBeNull {
            harassmentOrThrow() shouldBe 0.1
            harassmentThreateningOrThrow() shouldBe 0.0
            sexualOrThrow() shouldBe 0.2
            hateOrThrow() shouldBe 0.0
            hateThreateningOrThrow() shouldBe 0.0
            illicitOrThrow() shouldBe 0.0
            illicitViolentOrThrow() shouldBe 0.0
            selfHarmIntentOrThrow() shouldBe 0.0
            selfHarmInstructionsOrThrow() shouldBe 0.0
            selfHarmOrThrow() shouldBe 0.0
            sexualMinorsOrThrow() shouldBe 0.0
            violenceOrThrow() shouldBe 0.0
            violenceGraphicOrThrow() shouldBe 0.0
        }

        res.categoryAppliedInputTypesOrThrow() shouldNotBeNull {
            harassmentOrThrow().map { it.toString() }.toSet() shouldBe setOf("text")
            harassmentThreateningOrThrow().map { it.toString() }.toSet() shouldBe setOf("text")
            sexualOrThrow().map { it.toString() }.toSet() shouldBe setOf("text", "image")
            hateOrThrow().map { it.toString() }.toSet() shouldBe setOf("text")
            hateThreateningOrThrow().map { it.toString() }.toSet() shouldBe setOf("text")
            illicitOrThrow().map { it.toString() }.toSet() shouldBe setOf("text")
            illicitViolentOrThrow().map { it.toString() }.toSet() shouldBe setOf("text")
            selfHarmIntentOrThrow().map { it.toString() }.toSet() shouldBe setOf("text")
            selfHarmInstructionsOrThrow().map { it.toString() }.toSet() shouldBe
                setOf(
                    "text",
                )
            selfHarmOrThrow().map { it.toString() }.toSet() shouldBe setOf("text")
            sexualMinorsOrThrow().map { it.toString() }.toSet() shouldBe setOf("text")
            violenceOrThrow().map { it.toString() }.toSet() shouldBe setOf("text")
            val vg = violenceGraphicOrThrow()
            vg shouldHaveSize 1
            vg.map { it.toString() }.toSet() shouldBe setOf("image")
        }
    }

    @Test
    fun `Should respond with unexpected error for Moderation`() {
        openai
            .moderation {
                model = modelName
                inputContains("boom")
            }.respondsError(String::class) {
                body = "Kaboom!"
                contentType = ContentType.Text.Plain
                httpStatus = HttpStatusCode.BadRequest
                delay = 200.milliseconds
            }

        val params =
            ModerationCreateParams
                .builder()
                .model(modelName)
                .input("boom goes the dynamite")
                .build()

        val timedValue =
            measureTimedValue {
                shouldThrow<BadRequestException> {
                    client
                        .moderations()
                        .create(params)
                }
            }

        timedValue.duration shouldBeGreaterThan 200.milliseconds
        val exception = timedValue.value
        exception.statusCode() shouldBe HttpStatusCode.BadRequest.value
    }
}
