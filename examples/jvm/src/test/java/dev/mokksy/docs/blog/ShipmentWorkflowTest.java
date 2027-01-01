package dev.mokksy.docs.blog;

// [SRV-80]
// snips-start: blog_shipment
import com.fasterxml.jackson.databind.ObjectMapper;
import com.openai.client.OpenAIClient;
import com.openai.client.okhttp.OpenAIOkHttpClient;
import com.openai.core.JsonValue;
import com.openai.models.FunctionDefinition;
import com.openai.models.FunctionParameters;
import com.openai.models.chat.completions.ChatCompletion;
import com.openai.models.chat.completions.ChatCompletionCreateParams;
import com.openai.models.chat.completions.ChatCompletionFunctionTool;
import com.openai.models.chat.completions.ChatCompletionToolMessageParam;
import dev.mokksy.client.Mokksy;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class ShipmentWorkflowTest {
    static final ChatCompletionFunctionTool LOOKUP_ORDER = ChatCompletionFunctionTool.builder()
        .function(FunctionDefinition.builder()
            .name("lookup_order")
            .description("Look up a shipment by order ID")
            .parameters(FunctionParameters.builder()
                .putAdditionalProperty("type", JsonValue.from("object"))
                .putAdditionalProperty("properties", JsonValue.from(Map.of("orderId", Map.of("type", "string"))))
                .putAdditionalProperty("required", JsonValue.from(List.of("orderId")))
                .putAdditionalProperty("additionalProperties", JsonValue.from(false))
                .build())
            .build())
        .build();

    static String answerShipment(OpenAIClient client, String model, Function<String, Map<String, String>> lookup)
        throws Exception {
        var json = new ObjectMapper();
        var params = ChatCompletionCreateParams.builder()
            .model(model)
            .addUserMessage("Where is order A-42?")
            .addTool(LOOKUP_ORDER);
        var choice = client.chat().completions().create(params.build()).choicesOrThrow().get(0);
        var message = choice.messageOrThrow();
        var calls = message.toolCalls().orElse(List.of());
        if (!ChatCompletion.Choice.FinishReason.TOOL_CALLS.equals(choice.finishReason().orElse(null))
            || calls.size() != 1) {
            throw new IllegalStateException("Expected one shipment lookup");
        }

        var call = calls.get(0).asFunction();
        var function = call.functionOrThrow();
        if (!function.nameOrThrow().equals("lookup_order")) throw new IllegalStateException("Unexpected tool");
        var orderId = json.readTree(function.argumentsOrThrow()).path("orderId");
        if (!orderId.isTextual()) throw new IllegalStateException("Invalid order ID");

        var result = ChatCompletionToolMessageParam.builder()
            .toolCallId(call.idOrThrow())
            .content(json.writeValueAsString(lookup.apply(orderId.asText())))
            .build();
        var second = client.chat().completions().create(params.addMessage(message).addMessage(result).build());
        return second.choicesOrThrow().get(0).messageOrThrow().content().orElseThrow();
    }
// snips-end: blog_shipment

// snips-start: blog_shipment_test
    @Test
    void looksUpTheRequestedOrder() throws Exception {
        try (var mokksy = Mokksy.shared().scope()) {
            var client = OpenAIOkHttpClient.builder()
                .apiKey("test-key").baseUrl(mokksy.baseUrl() + "/v1")
                .maxRetries(0).timeout(Duration.ofSeconds(5))
                .build();
            var model = "shipment-test";
            var first = mokksy.openai().chat().model(model).userMessageContains("A-42").once()
                .reply(r -> r.toolCall("lookup_order", Map.of("orderId", "A-42"), "call-shipment"));
            var followUp = mokksy.openai().chat().model(model).toolResultContains("out for delivery")
                .replyText("Order A-42 is out for delivery.");

            var lookedUp = new ArrayList<String>();
            var answer = answerShipment(client, model, id -> {
                lookedUp.add(id);
                return Map.of("status", "out for delivery");
            });

            assertThat(lookedUp).containsExactly("A-42");
            assertThat(answer).isEqualTo("Order A-42 is out for delivery.");
            first.verify(1);
            followUp.verify(1);
            assertThat(first.requests().get(0).body("/tools/0/function/name")).isEqualTo("lookup_order");
            var request = followUp.requests().get(0);
            assertThat(request.body("/messages/1/tool_calls/0/id")).isEqualTo("call-shipment");
            assertThat(request.body("/messages/2/tool_call_id")).isEqualTo("call-shipment");
            assertThat(request.body("/messages/2/content")).isEqualTo("{\"status\":\"out for delivery\"}");
        }
    }
}
// snips-end: blog_shipment_test
