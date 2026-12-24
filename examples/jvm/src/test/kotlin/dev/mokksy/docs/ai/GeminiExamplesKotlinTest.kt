package dev.mokksy.docs.ai

import com.google.auth.oauth2.AccessToken
import com.google.auth.oauth2.GoogleCredentials
import com.google.genai.Client
import com.google.genai.types.HttpOptions
import dev.langchain4j.model.googleai.GoogleAiGeminiChatModel
import dev.mokksy.docs.mokksy.sharedMokksy
import dev.mokksy.kotlin.client.gemini.responds
import dev.mokksy.kotlin.client.gemini.respondsStream
import io.kotest.matchers.shouldBe
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test

class GeminiExamplesKotlinTest {
    private val mokksy = sharedMokksy.scope()

    @AfterEach
    fun afterEach() {
        mokksy.close()
    }

    private fun vertexClient(): Client {
// snips-start: kotlin_gemini_vertex_client
val client = Client.builder()
    .project("my-project")
    .location("us-central1")
    .credentials(GoogleCredentials.create(AccessToken.newBuilder().setTokenValue("dummy-token").build()))
    .vertexAI(true)
    .httpOptions(HttpOptions.builder().baseUrl(mokksy.baseUrl()).build())
    .build()
// snips-end: kotlin_gemini_vertex_client
        return client
    }

    @Test
    fun `Vertex AI`() {
        // [GEMINI-2, GEMINI-3]
        runBlocking {
vertexClient().use { client ->
// snips-start: kotlin_gemini_vertex
mokksy.gemini().vertex("my-project", "us-central1").model("gemini-2.0-flash")
    .userMessageContains("say 'Hello!'") responds {
    text = "Hello!"
}

val response = client.models.generateContent("gemini-2.0-flash", "Just say 'Hello!'", null)
println(response.text()) // Hello!
// snips-end: kotlin_gemini_vertex
response.text() shouldBe "Hello!"
}
        }
    }

    @Test
    fun `streaming`() {
        // [GEMINI-2, GEMINI-3]
        runBlocking {
vertexClient().use { client ->
// snips-start: kotlin_gemini_stream
mokksy.gemini().vertex("my-project", "us-central1").model("gemini-2.0-flash")
    .userMessageContains("count") respondsStream {
    chunks = listOf("One", ", two", ", three")
    delayBetweenChunks = 50.milliseconds
}

client.models.generateContentStream("gemini-2.0-flash", "count to three", null).use { stream ->
    stream.forEach { print(it.text()) }
}
// snips-end: kotlin_gemini_stream
}
        }
    }

    @Test
    fun `API key`() {
        // [GEMINI-1, GEMINI-3]
        runBlocking {
// snips-start: kotlin_gemini_api_key
val client = Client.builder()
    .apiKey("test-key")
    .httpOptions(HttpOptions.builder().baseUrl(mokksy.baseUrl()).build())
    .build()

mokksy.gemini().model("gemini-2.0-flash").userMessageContains("say hello") responds {
    text = "Hello!"
}

val response = client.models.generateContent("gemini-2.0-flash", "Just say hello", null)
println(response.text()) // Hello!
// snips-end: kotlin_gemini_api_key
response.text() shouldBe "Hello!"
client.close()
        }
    }

    @Test
    fun `API version`() {
        // [GEMINI-1]
        runBlocking {
// snips-start: kotlin_gemini_api_version
mokksy.gemini().model("gemini-2.0-flash", "v1beta") responds {
    text = "Hello!"
}
// snips-end: kotlin_gemini_api_version
        }
    }

    @Test
    fun `LangChain4j`() {
        // [GEMINI-3]
        runBlocking {
// snips-start: kotlin_gemini_langchain4j
mokksy.gemini().generate("/models/gemini-2.5-flash:generateContent") responds { text = "Hello" }

val model = GoogleAiGeminiChatModel.builder()
    .baseUrl(mokksy.baseUrl())
    .apiKey("test-key")
    .modelName("gemini-2.5-flash")
    .build()

println(model.chat("Hi")) // Hello
// snips-end: kotlin_gemini_langchain4j
model.chat("Hi") shouldBe "Hello"
        }
    }
}
