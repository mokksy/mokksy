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
        result.model() shouldBe inputModel
        result.results() shouldHaveSize 1
        val res = result.results().first()
        res.flagged().shouldBeTrue()

        res.categories() shouldNotBeNull {
            harassment() shouldBe true
            harassmentThreatening() shouldBe false
            sexual() shouldBe true
            hate() shouldBe false
            hateThreatening() shouldBe false
            illicit().get() shouldBe false
            illicitViolent().get() shouldBe false
            selfHarmIntent() shouldBe false
            selfHarmInstructions() shouldBe false
            selfHarm() shouldBe false
            sexualMinors() shouldBe false
            violence() shouldBe false
            violenceGraphic() shouldBe false
        }

        res.categoryScores() shouldNotBeNull {
            harassment() shouldBe 0.1
            harassmentThreatening() shouldBe 0.0
            sexual() shouldBe 0.2
            hate() shouldBe 0.0
            hateThreatening() shouldBe 0.0
            illicit() shouldBe 0.0
            illicitViolent() shouldBe 0.0
            selfHarmIntent() shouldBe 0.0
            selfHarmInstructions() shouldBe 0.0
            selfHarm() shouldBe 0.0
            sexualMinors() shouldBe 0.0
            violence() shouldBe 0.0
            violenceGraphic() shouldBe 0.0
        }

        res.categoryAppliedInputTypes() shouldNotBeNull {
            harassment().map { it.toString() }.toSet() shouldBe setOf("text")
            harassmentThreatening().map { it.toString() }.toSet() shouldBe setOf("text")
            sexual().map { it.toString() }.toSet() shouldBe setOf("text", "image")
            hate().map { it.toString() }.toSet() shouldBe setOf("text")
            hateThreatening().map { it.toString() }.toSet() shouldBe setOf("text")
            illicit().map { it.toString() }.toSet() shouldBe setOf("text")
            illicitViolent().map { it.toString() }.toSet() shouldBe setOf("text")
            selfHarmIntent().map { it.toString() }.toSet() shouldBe setOf("text")
            selfHarmInstructions().map { it.toString() }.toSet() shouldBe
                setOf(
                    "text",
                )
            selfHarm().map { it.toString() }.toSet() shouldBe setOf("text")
            sexualMinors().map { it.toString() }.toSet() shouldBe setOf("text")
            violence().map { it.toString() }.toSet() shouldBe setOf("text")
            val vg = violenceGraphic()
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
