package dev.mokksy.gemini.conformance

import com.google.auth.oauth2.AccessToken
import com.google.auth.oauth2.GoogleCredentials
import com.google.genai.Client
import com.google.genai.types.Content
import com.google.genai.types.GenerateContentConfig
import com.google.genai.types.HttpOptions
import com.google.genai.types.Part
import dev.mokksy.kotlin.client.gemini.GeminiStub
import io.github.oshai.kotlinlogging.KotlinLogging
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import java.time.Instant
import kotlin.random.Random

internal fun geminiClient(
    baseUrl: String,
    projectId: String,
    locationId: String,
): Client =
    Client
        .builder()
        .project(projectId)
        .location(locationId)
        .credentials(GoogleCredentials.create(AccessToken.newBuilder().setTokenValue("dummy-token").build()))
        .vertexAI(true)
        .httpOptions(HttpOptions.builder().baseUrl(baseUrl).build())
        .build()

internal val geminiModels = arrayOf(
    "gemini-2.0-flash",
    "gemini-2.0-flash-lite",
    "gemini-2.5-flash-preview-04-17",
    "gemini-2.5-pro-preview-03-25",
)

internal abstract class AbstractGeminiTest {
    protected val gemini = mokksy.gemini()
    protected val logger = KotlinLogging.logger(name = javaClass.canonicalName!!)
    protected val projectId: String = "1234567890"
    protected val locationId: String = "amsterdam-central1"
    protected var temperatureValue: Double = -1.0
    protected var seedValue: Int = -1
    protected var topPValue: Double = -1.0
    protected var topKValue: Long = -1
    protected var maxCompletionTokensValue: Long = -1
    protected lateinit var modelName: String
    protected lateinit var startTimestamp: Instant

    protected val client: Client = geminiClient(mokksy.baseUrl(), projectId, locationId)

    @BeforeEach
    fun beforeEach() {
        modelName = geminiModels.random()
        seedValue = Random.nextInt(1, 100500)
        topPValue = Random.nextDouble(0.1, 1.0)
        topKValue = Random.nextLong(1, 42)
        temperatureValue = Random.nextDouble(0.0, 1.0)
        maxCompletionTokensValue = Random.nextLong(100, 500)
        startTimestamp = Instant.now()
    }

    @AfterEach
    suspend fun afterEach() = mokksy.verifyNoUnexpectedRequests()

    protected fun vertexPath(action: String): String =
        GeminiStub.vertexPath("v1beta1", projectId, locationId, modelName, action)

    protected fun generateContentConfig(systemPrompt: String): GenerateContentConfig.Builder =
        GenerateContentConfig
            .builder()
            .seed(seedValue)
            .maxOutputTokens(maxCompletionTokensValue.toInt())
            .temperature(temperatureValue.toFloat())
            .topK(topKValue.toFloat())
            .topP(topPValue.toFloat())
            .systemInstruction(
                Content
                    .builder()
                    .role("system")
                    .parts(Part.fromText(systemPrompt))
                    .build(),
            )

    protected fun requestMutators(): Array<GenerateContentConfig.Builder.() -> Unit> =
        arrayOf(
            { topK(Random.nextDouble(0.1, 1.0).toFloat()) },
            { topP(Random.nextDouble(0.1, 1.0).toFloat()) },
            { temperature(Random.nextDouble(0.1, 1.0).toFloat()) },
            { maxOutputTokens(Random.nextInt(100, 500)) },
        )
}
