package dev.mokksy.kotlin.client.responses

import com.openai.models.responses.Response
import io.kotest.matchers.comparables.shouldBeGreaterThanOrEqualTo
import io.kotest.matchers.longs.shouldBeLessThanOrEqual
import io.kotest.matchers.longs.shouldBeNonNegative
import io.kotest.matchers.longs.shouldBePositive
import io.kotest.matchers.optional.shouldBePresent
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldStartWith
import dev.mokksy.kotlin.client.AbstractOpenaiTest
import dev.mokksy.kotlin.client.MokksyServer
import dev.mokksy.kotlin.client.openai.ResponsesSpec
import dev.mokksy.kotlin.client.openai.responses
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
        modelName = arrayOf("gpt-6.3-astra", "gpt-6.2-sol", "gpt-6.1-terra", "gpt-6-luna").random()
        maxCompletionTokensValue = Random.nextLong(100, 500)
    }

    protected fun verifyResponse(response: Response) {
        response.idOrThrow() shouldStartWith "resp_"

        response
            .modelOrThrow()
            .chat()
            .orElseThrow()
            .asString() shouldBe modelName

        response.temperature().orElseThrow() shouldBe temperatureValue
        response.maxOutputTokens().orElseThrow() shouldBe maxCompletionTokensValue

        response.createdAtOrThrow() shouldBeGreaterThanOrEqualTo startTimestamp.epochSecond.toDouble()

        response.usage() shouldBePresent {
            it.outputTokensOrThrow().shouldBeLessThanOrEqual(maxCompletionTokensValue)
            it.outputTokensOrThrow().shouldBePositive()
            it.inputTokensOrThrow().shouldBePositive()
            it.inputTokensDetailsOrThrow().cachedTokensOrThrow().shouldBeNonNegative()
            it.outputTokensDetailsOrThrow().reasoningTokensOrThrow().shouldBePositive()
        }
    }
}
