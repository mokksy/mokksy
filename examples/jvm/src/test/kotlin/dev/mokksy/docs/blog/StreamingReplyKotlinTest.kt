package dev.mokksy.docs.blog

// [SRV-80, SRV-145]
// snips-start: blog_stream
import com.openai.client.OpenAIClient
import com.openai.client.okhttp.OpenAIOkHttpClient
import com.openai.errors.OpenAIException
import com.openai.errors.RateLimitException
import com.openai.models.chat.completions.ChatCompletionChunk
import com.openai.models.chat.completions.ChatCompletionCreateParams
import dev.mokksy.kotlin.client.Mokksy
import dev.mokksy.kotlin.client.shared
import dev.mokksy.kotlin.client.SseScript
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import java.time.Duration
import kotlin.jvm.optionals.getOrNull
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test

fun renderReply(client: OpenAIClient, model: String, render: (String) -> Unit): String {
    val params = ChatCompletionCreateParams.builder()
        .model(model)
        .addUserMessage("When does the train leave?")
        .build()
    val text = StringBuilder()
    var finishReason: ChatCompletionChunk.Choice.FinishReason? = null
    client.chat().completions().createStreaming(params).use { stream ->
        stream.stream().forEach { chunk ->
            chunk.choicesOrThrow().forEach { choice ->
                val delta = choice.deltaOrThrow().content().getOrNull()
                if (!delta.isNullOrEmpty()) {
                    text.append(delta)
                    render(text.toString())
                }
                finishReason = choice.finishReason().getOrNull() ?: finishReason
            }
        }
    }
    check(finishReason == ChatCompletionChunk.Choice.FinishReason.STOP) { "Reply did not finish normally" }
    return text.toString()
}
// snips-end: blog_stream

// snips-start: blog_stream_deltas
class StreamingReplyKotlinTest {
    private val mokksy = runBlocking { Mokksy.shared().scope() }
    private val client = OpenAIOkHttpClient.builder()
        .apiKey("test-key").baseUrl("${mokksy.baseUrl()}/v1")
        .maxRetries(0).timeout(Duration.ofSeconds(5))
        .build()

    @AfterEach
    fun stop() = mokksy.close()

    @Test
    fun `renders partial text before returning the completed reply`(): Unit = runBlocking {
        val streamModel = "train-stream"
        mokksy.openai.chat { model = streamModel } replyStream listOf("The train leaves", " at 18:10.")
        val updates = mutableListOf<String>()

        val completed = renderReply(client, streamModel) { updates += it }

        updates shouldContainExactly listOf("The train leaves", "The train leaves at 18:10.")
        completed shouldBe "The train leaves at 18:10."
    }
// snips-end: blog_stream_deltas

// snips-start: blog_stream_rate_limit
    @Test
    fun `renders nothing when the provider rejects the request`(): Unit = runBlocking {
        val limitedModel = "train-rate-limit"
        mokksy.openai.chat { model = limitedModel }.replyError(429) {
            message = "Too many requests"
            type = "rate_limit_error"
        }
        val updates = mutableListOf<String>()

        shouldThrow<RateLimitException> { renderReply(client, limitedModel) { updates += it } }
        updates.shouldBeEmpty()
    }
// snips-end: blog_stream_rate_limit

// snips-start: blog_stream_dropped
    @Test
    fun `keeps the partial text when the connection drops`(): Unit = runBlocking {
        val droppedModel = "train-dropped"
        val chunk = mapOf(
            "id" to "chunk-1", "object" to "chat.completion.chunk", "created" to 0, "model" to droppedModel,
            "choices" to listOf(mapOf("index" to 0, "delta" to mapOf("content" to "The train leaves"))),
        )
        mokksy.sse("/v1/chat/completions") { body("/model", droppedModel) }
            .replyScript(SseScript().send(chunk).abort { delay = 50.milliseconds })
        val updates = mutableListOf<String>()

        shouldThrow<OpenAIException> { renderReply(client, droppedModel) { updates += it } }
        updates shouldContainExactly listOf("The train leaves")
    }
}
// snips-end: blog_stream_dropped
