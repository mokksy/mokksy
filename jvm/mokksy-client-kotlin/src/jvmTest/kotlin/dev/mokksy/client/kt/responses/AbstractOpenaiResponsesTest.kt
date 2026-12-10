package dev.mokksy.client.kt.responses

import io.kotest.matchers.comparables.shouldBeGreaterThanOrEqualTo
import io.kotest.matchers.longs.shouldBeLessThanOrEqual
import io.kotest.matchers.longs.shouldBeNonNegative
import io.kotest.matchers.longs.shouldBePositive
import io.kotest.matchers.optional.shouldBePresent
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldStartWith
import dev.mokksy.client.kt.AbstractOpenaiTest
import dev.mokksy.client.kt.MokksyServer
import dev.mokksy.client.kt.openai.ResponsesSpec
import dev.mokksy.client.kt.mokksy
import dev.mokksy.client.kt.openai.responses
import io.github.oshai.kotlinlogging.KotlinLogging
import org.junit.jupiter.api.BeforeEach
import java.time.Instant
import kotlin.random.Random

/** Keeps the legacy `openai.responses { }` call shape so the ported tests differ only in setup. */
internal class OpenaiFacade(private val server: MokksyServer) {
    fun responses(block: ResponsesSpec.() -> Unit) = server.openai().responses(block)
}

internal abstract class AbstractOpenaiResponsesTest : AbstractOpenaiTest() {
    protected val logger = KotlinLogging.logger(name = javaClass.canonicalName!!)
    protected val openai = OpenaiFacade(mokksy)
    protected val startTimestamp: Instant = Instant.now()
    protected var maxCompletionTokensValue: Long = -1

    @BeforeEach
    fun beforeEachResponses() {
        // The SDK only resolves `model().chat()` for known chat model names.
        modelName = arrayOf("gpt-4o", "gpt-4o-mini", "o1", "o1-mini", "o3-mini").random()
        maxCompletionTokensValue = Random.nextLong(100, 500)
    }

    protected fun verifyResponse(response: com.openai.models.responses.Response) {
        response.id() shouldStartWith "resp_"

        response
            .model()
            .chat()
            .orElseThrow()
            .asString() shouldBe modelName

        response.temperature().orElseThrow() shouldBe temperatureValue
        response.maxOutputTokens().orElseThrow() shouldBe maxCompletionTokensValue

        response.createdAt() shouldBeGreaterThanOrEqualTo startTimestamp.epochSecond.toDouble()

        response.usage() shouldBePresent {
            it.outputTokens().shouldBeLessThanOrEqual(maxCompletionTokensValue)
            it.outputTokens().shouldBePositive()
            it.inputTokens().shouldBePositive()
            it.inputTokensDetails().cachedTokens().shouldBeNonNegative()
            it.outputTokensDetails().reasoningTokens().shouldBePositive()
        }
    }
}
