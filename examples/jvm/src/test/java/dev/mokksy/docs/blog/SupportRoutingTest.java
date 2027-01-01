package dev.mokksy.docs.blog;

import com.openai.client.okhttp.OpenAIOkHttpClient;
import com.openai.models.chat.completions.ChatCompletionCreateParams;
import dev.mokksy.client.Mokksy;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class SupportRoutingTest {
    @Test
    void suggestsAQueueForABillingTicket() {
        // [SRV-80]
        try (var mokksy = Mokksy.shared().scope()) {
// snips-start: blog_routing
mokksy.openai().chat()
    .model("support-routing-test")
    .userMessageContains("I was charged twice.")
    .replyText("{\"queue\":\"billing\"}");
// snips-end: blog_routing

            var client = OpenAIOkHttpClient.builder().apiKey("test-key").baseUrl(mokksy.baseUrl() + "/v1").build();
            var completion = client.chat().completions().create(ChatCompletionCreateParams.builder()
                .model("support-routing-test")
                .addUserMessage("I was charged twice.")
                .build());
            assertThat(completion.choicesOrThrow().get(0).messageOrThrow().content())
                .contains("{\"queue\":\"billing\"}");
        }
    }
}
