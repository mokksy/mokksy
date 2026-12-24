package dev.mokksy.docs.home

import com.openai.client.okhttp.OpenAIOkHttpClient
import com.openai.models.chat.completions.ChatCompletionCreateParams
import dev.mokksy.kotlin.client.HttpStub
import dev.mokksy.kotlin.client.MokksyServer
import dev.mokksy.kotlin.client.StreamScript
import dev.mokksy.kotlin.client.StreamStub
import dev.mokksy.kotlin.client.responds
import dev.mokksy.kotlin.client.shared
import dev.mokksy.kotlin.client.start
import io.kotest.matchers.shouldBe
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Test

class HomeExamplesKotlinTest {
    @Test
    fun `simple post`() {
        // [SRV-73]
        runBlocking {
// snips-start: kotlin_home_simple_post
MokksyServer.start().use { mokksy ->
    mokksy.stub(HttpStub.Method.POST, "/items")
        .bodyContains("widget")
        .reply(
            """{"id":"42"}""",
            status = HttpStub.BodyStatus(201),
            contentType = "application/json",
            headers = mapOf("Location" to "/items/42"),
        )

    val request = HttpRequest.newBuilder(URI.create(mokksy.baseUrl() + "/items"))
        .header("Content-Type", "application/json")
        .POST(HttpRequest.BodyPublishers.ofString("""{"name":"widget"}"""))
        .build()
    val reply = HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.ofString())
    println(reply.body()) // {"id":"42"}
}
// snips-end: kotlin_home_simple_post
        }
    }

    @Test
    fun `streaming response`() {
        // [SRV-75, SRV-76]
        runBlocking {
// snips-start: kotlin_home_streaming_response
MokksyServer.start().use { mokksy ->
    mokksy.stream("/stream")
        .framing(StreamStub.Framing.RAW)
        .replyScript(
            StreamScript()
                .chunk("Hello")
                .chunk(" World", 50.milliseconds),
        )

    val request = HttpRequest.newBuilder(URI.create(mokksy.baseUrl() + "/stream"))
        .POST(HttpRequest.BodyPublishers.noBody()).build()
    val reply = HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.ofString())
    println(reply.body()) // Hello World
}
// snips-end: kotlin_home_streaming_response
        }
    }

    @Test
    fun `multipart upload`() {
        // [CLIENT-20]
        runBlocking {
// snips-start: kotlin_home_multipart_file_upload
MokksyServer.start().use { mokksy ->
    mokksy.stub(HttpStub.Method.POST, "/upload")
        .matchEquals("/description", "\"Mokksy upload\"")
        .matchEquals("/avatar/filename", "\"photo.bin\"")
        .reply("file-upload-ok")

    val boundary = "mokksy-upload"
    val form = listOf(
        "--$boundary",
        """Content-Disposition: form-data; name="description"""", "", "Mokksy upload",
        "--$boundary",
        """Content-Disposition: form-data; name="avatar"; filename="photo.bin"""",
        "Content-Type: application/octet-stream", "", "expected",
        "--$boundary--", "",
    ).joinToString("\r\n")
    val request = HttpRequest.newBuilder(URI.create(mokksy.baseUrl() + "/upload"))
        .header("Content-Type", "multipart/form-data; boundary=$boundary")
        .POST(HttpRequest.BodyPublishers.ofString(form))
        .build()
    val response = HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.ofString())
    println(response.body()) // file-upload-ok
}
// snips-end: kotlin_home_multipart_file_upload
        }
    }

    @Test
    fun `failure`() {
        // [SRV-72, SRV-73]
        runBlocking {
// snips-start: kotlin_home_failure_simulation
MokksyServer.start().use { mokksy ->
    mokksy.stub(HttpStub.Method.POST, "/payments").reply(
        """{"error":"rate_limited"}""",
        status = HttpStub.BodyStatus(429),
        contentType = "application/json",
        headers = mapOf("Retry-After" to "30"),
    )

    val request = HttpRequest.newBuilder(URI.create(mokksy.baseUrl() + "/payments"))
        .POST(HttpRequest.BodyPublishers.noBody()).build()
    val reply = HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.ofString())
    println(reply.statusCode()) // 429
}
// snips-end: kotlin_home_failure_simulation
        }
    }

    @Test
    fun `OpenAI chat`() {
        // [SRV-80]
        runBlocking {
// snips-start: kotlin_home_openai_chat_completion
// The suite shares the server. Closing this scope removes only this test’s stubs.
MokksyServer.shared().scope().use { mokksy ->
    // Stub a chat completion
    mokksy.openai().chat()
        .model("gpt-6-luna")
        .userMessageContains("say 'Hello!'") responds {
        text = "Hello!"
    }

    // Use the official OpenAI SDK
    val client = OpenAIOkHttpClient.builder()
        .apiKey("test-key")
        .baseUrl("${mokksy.baseUrl()}/v1")
        .build()

    val result = client.chat().completions().create(
        ChatCompletionCreateParams.builder()
            .model("gpt-6-luna")
            .addUserMessage("Just say 'Hello!'")
            .build())

    println(result.choices().get().first().message().get().content().get()) // Hello!
    result.choices().get().first().message().get().content().get() shouldBe "Hello!"
}
// snips-end: kotlin_home_openai_chat_completion
        }
    }
}
