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
        model: String,
        stream: String,
    ) = HttpClient().use { http ->
        http
            .post(mokksy.baseUrl() + "/api/chat") {
                header("content-type", "application/json")
                setBody("""{"model":"$model",$stream"messages":[{"role":"user","content":"x"}]}""")
            }.bodyAsText()
    }

    @Test
    suspend fun `replyText, replyStream and replyError select by stream flag`() {
        // [CLIENT-36]
        val model = "llama-${UUID.randomUUID()}"
        mokksy.ollama().chat().model(model).replyText("buffered")
        mokksy.ollama().chat().model(model).replyStream(listOf("a", "b"))

        chat(model, """"stream":false,""") shouldContain "buffered"
        chat(model, """"stream":true,""").trim().lines().size shouldBe 4
        chat(model, "").trim().lines().size shouldBe 4

        mokksy.ollama().chat().model(model).replyError(500, """{"error":"boom"}""", "application/json")
        chat(model, """"stream":false,""") shouldContain "boom"
        chat(model, """"stream":true,""") shouldContain "boom"
    }
}
