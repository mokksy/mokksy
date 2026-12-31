package dev.mokksy.kotlin.client

import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.ktor.client.HttpClient
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import org.junit.jupiter.api.Test
import java.util.UUID

internal class OllamaStreamSelectionTest : ScopedMokksyTest() {
    private suspend fun chat(
        modelId: String,
        stream: String,
    ) = HttpClient().use { http ->
        http
            .post(mokksy.baseUrl() + "/api/chat") {
                header("content-type", "application/json")
                setBody("""{"model":"$modelId",$stream"messages":[{"role":"user","content":"x"}]}""")
            }.bodyAsText()
    }

    @Test
    suspend fun `replyText, replyStream and replyError select by stream flag`() {
        // [CLIENT-36]
        val modelId = "llama-${UUID.randomUUID()}"
        mokksy.ollama.chat { model = modelId }.replyText("buffered")
        mokksy.ollama.chat { model = modelId }.replyStream(listOf("a", "b"))

        chat(modelId, """"stream":false,""") shouldContain "buffered"
        chat(modelId, """"stream":true,""").trim().lines().size shouldBe 4
        chat(modelId, "").trim().lines().size shouldBe 4

        mokksy.ollama.chat { model = modelId }.replyError(500) { message = "boom" }
        chat(modelId, """"stream":false,""") shouldContain "boom"
        chat(modelId, """"stream":true,""") shouldContain "boom"
    }
}
