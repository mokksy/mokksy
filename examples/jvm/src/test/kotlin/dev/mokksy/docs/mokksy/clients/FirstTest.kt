package dev.mokksy.docs.mokksy.clients

// snips-start: clients_first_kotlin
import dev.mokksy.kotlin.client.MokksyServer
import dev.mokksy.kotlin.client.responds
import dev.mokksy.kotlin.client.start

suspend fun main() {
    MokksyServer.start().use { mokksy ->
        mokksy.openai().chat().model("gpt-6-luna").userMessageContains("hello") responds {
            text = "Hi there"
        }

        // point the OpenAI SDK at mokksy.baseUrl() + "/v1" and run your code

        mokksy.verifyNoUnexpectedRequests()
    }
}
// snips-end: clients_first_kotlin
