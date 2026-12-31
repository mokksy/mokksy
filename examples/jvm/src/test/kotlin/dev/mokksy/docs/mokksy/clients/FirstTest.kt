package dev.mokksy.docs.mokksy.clients

// snips-start: clients_first_kotlin
import dev.mokksy.kotlin.client.Mokksy
import dev.mokksy.kotlin.client.start

suspend fun main() {
    Mokksy.start().use { mokksy ->
        mokksy.openai.chat { model = "gpt-6-luna"; userMessageContains("hello") } reply {
            text = "Hi there"
        }

        // point the OpenAI SDK at mokksy.baseUrl() + "/v1" and run your code

        mokksy.verifyNoUnexpectedRequests()
    }
}
// snips-end: clients_first_kotlin
