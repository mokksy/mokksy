package dev.mokksy.client.kt.anthropic

import com.anthropic.client.AnthropicClient
import com.anthropic.client.okhttp.AnthropicOkHttpClient
import dev.mokksy.client.kt.mokksy
import io.github.oshai.kotlinlogging.KotlinLogging
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import java.util.UUID
import kotlin.random.Random

internal abstract class AbstractAnthropicTest {
    protected val client: AnthropicClient =
        AnthropicOkHttpClient.builder().apiKey("my-anthropic-api-key").baseUrl(mokksy.baseUrl())
            .responseValidation(true).build()
    protected val logger = KotlinLogging.logger(name = javaClass.canonicalName!!)
    protected var temperatureValue = 0.0
    protected var maxTokensValue = 0L
    protected lateinit var userIdValue: String
    protected lateinit var modelName: String
    protected lateinit var seedValue: String

    @BeforeEach
    fun beforeEach() {
        seedValue = UUID.randomUUID().toString()
        modelName = "claude-${UUID.randomUUID()}"
        userIdValue = UUID.randomUUID().toString()
        temperatureValue = Random.nextDouble(0.0, 1.0)
        maxTokensValue = Random.nextLong(100, 500)
    }

    @AfterEach
    suspend fun afterEach() = mokksy.verifyNoUnexpectedRequests()
}
