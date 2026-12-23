package dev.mokksy.docs.mokksy.clients;

// snips-start: clients_first_java
import dev.mokksy.client.MokksyServer;

class FirstTest {
    public static void main(String[] args) throws Exception {
        try (var mokksy = MokksyServer.start()) {
            mokksy.openai().chat().model("gpt-6-luna").userMessageContains("hello").replyText("Hi there");

            // point the OpenAI SDK at mokksy.baseUrl() + "/v1" and run your code

            mokksy.verifyNoUnexpectedRequests();
        }
    }
}
// snips-end: clients_first_java
