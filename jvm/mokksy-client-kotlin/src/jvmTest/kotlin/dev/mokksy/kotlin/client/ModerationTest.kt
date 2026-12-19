package dev.mokksy.kotlin.client

import dev.mokksy.kotlin.client.openai.responds
import com.openai.errors.BadRequestException
import com.openai.models.moderations.ModerationCreateParams
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.comparables.shouldBeGreaterThan
import io.kotest.matchers.comparables.shouldBeGreaterThanOrEqualTo
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.measureTimedValue

// Ported from ai-mocks-openai ModerationOpenaiTest
internal class ModerationTest : AbstractOpenaiTest() {
    @Test
    suspend fun `should respond to moderation`() {
        // [CLIENT-27]
        val inputModel = "omni-moderation-latest"
                mokksy.openai().moderation().model(inputModel).inputContains("Hello world") responds {
            flagged = true
            delay = 200.milliseconds
            category(name = "harassment", score = 0.1, inputTypes = listOf("text"))
            category(name = "sexual", score = 0.2, inputTypes = listOf("text", "image"))
        }
        val params = ModerationCreateParams.builder().model(inputModel).input("Hello world, this is a test").build()

        val timed = measureTimedValue { client.moderations().create(params) }

        timed.duration shouldBeGreaterThanOrEqualTo 200.milliseconds
        val result = timed.value
        result.modelOrThrow() shouldBe inputModel
        result.resultsOrThrow() shouldHaveSize 1
        val res = result.resultsOrThrow().first()
        res.flaggedOrThrow().shouldBeTrue()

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
    suspend fun `should respond with unexpected error for moderation`() {
        // [CLIENT-23]
        mokksy.openai().moderation().model(modelName).inputContains("boom") respondsError {
            body = "Kaboom!"
            contentType = "text/plain"
            status = 400
            delay = 200.milliseconds
        }
        val params = ModerationCreateParams.builder().model(modelName).input("boom goes the dynamite").build()

        val timed = measureTimedValue { shouldThrow<BadRequestException> { client.moderations().create(params) } }

        timed.duration shouldBeGreaterThan 200.milliseconds
        timed.value.statusCode() shouldBe 400
    }
}
