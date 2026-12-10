package dev.mokksy.client.kt

import com.openai.client.OpenAIClient
import com.openai.client.okhttp.OpenAIOkHttpClient
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import kotlin.random.Random

/** One mock server per JVM, shared by all tests; random values keep tests parallel-safe. */
internal val mokksy: MokksyServer by lazy {
    MokksyServer.start().also { s -> Runtime.getRuntime().addShutdownHook(Thread { s.close() }) }
}

internal abstract class AbstractOpenaiTest {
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

    @AfterEach
    suspend fun afterEach() = mokksy.verifyNoUnexpectedRequests()
}
