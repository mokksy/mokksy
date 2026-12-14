package dev.mokksy.kotlin.client

import com.openai.client.OpenAIClient
import com.openai.client.okhttp.OpenAIOkHttpClient
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.BeforeEach
import kotlin.random.Random

/** Shared server for JVM tests that use separate scopes. */
internal val mokksy: MokksyServer by lazy { runBlocking { MokksyServer.shared() } }

internal abstract class AbstractOpenaiTest : ScopedMokksyTest() {
    protected val client: OpenAIClient =
        OpenAIOkHttpClient.builder().apiKey("dummy").baseUrl("${mokksy.baseUrl()}/v1").responseValidation(true).build()
    protected lateinit var modelName: String
    protected var seedValue = 0
    protected var temperatureValue = 0.0

    @BeforeEach
    fun beforeEach() {
        modelName = "gpt-${Random.nextInt(100000)}"
        seedValue = Random.nextInt(1, 100500)
        temperatureValue = Random.nextDouble(0.0, 1.0)
    }
}
