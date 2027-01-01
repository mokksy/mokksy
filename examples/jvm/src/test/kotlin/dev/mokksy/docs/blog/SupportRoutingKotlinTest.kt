package dev.mokksy.docs.blog

import com.openai.client.okhttp.OpenAIOkHttpClient
import com.openai.models.chat.completions.ChatCompletionCreateParams
import dev.mokksy.kotlin.client.Mokksy
import dev.mokksy.kotlin.client.shared
import io.kotest.matchers.shouldBe
import kotlin.jvm.optionals.getOrNull
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Test

class SupportRoutingKotlinTest {
    @Test
    fun `suggests a queue for a billing ticket`(): Unit = runBlocking {
        // [SRV-80]
        Mokksy.shared().scope().use { mokksy ->
// snips-start: blog_routing
mokksy.openai.chat {
    model = "support-routing-test"
    userMessageContains("I was charged twice.")
} replyText """{"queue":"billing"}"""
// snips-end: blog_routing

            val client = OpenAIOkHttpClient.builder().apiKey("test-key").baseUrl("${mokksy.baseUrl()}/v1").build()
            val completion = client.chat().completions().create(
                ChatCompletionCreateParams.builder()
                    .model("support-routing-test")
                    .addUserMessage("I was charged twice.")
                    .build(),
            )
            completion.choicesOrThrow().first().messageOrThrow().content().getOrNull() shouldBe """{"queue":"billing"}"""
        }
    }
}
