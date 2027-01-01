package dev.mokksy.docs.blog

// [SRV-80]
// snips-start: blog_shipment
import com.openai.client.OpenAIClient
import com.openai.client.okhttp.OpenAIOkHttpClient
import com.openai.core.JsonValue
import com.openai.models.FunctionDefinition
import com.openai.models.FunctionParameters
import com.openai.models.chat.completions.ChatCompletion
import com.openai.models.chat.completions.ChatCompletionCreateParams
import com.openai.models.chat.completions.ChatCompletionFunctionTool
import com.openai.models.chat.completions.ChatCompletionToolMessageParam
import dev.mokksy.kotlin.client.Mokksy
import dev.mokksy.kotlin.client.shared
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import java.time.Duration
import kotlin.jvm.optionals.getOrNull
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Test

private val lookupOrder = ChatCompletionFunctionTool.builder()
    .function(
        FunctionDefinition.builder()
            .name("lookup_order")
            .description("Look up a shipment by order ID")
            .parameters(
                FunctionParameters.builder()
                    .putAdditionalProperty("type", JsonValue.from("object"))
                    .putAdditionalProperty("properties", JsonValue.from(mapOf("orderId" to mapOf("type" to "string"))))
                    .putAdditionalProperty("required", JsonValue.from(listOf("orderId")))
                    .putAdditionalProperty("additionalProperties", JsonValue.from(false))
                    .build(),
            )
            .build(),
    )
    .build()

fun answerShipment(client: OpenAIClient, model: String, lookup: (String) -> Map<String, String>): String {
    val params = ChatCompletionCreateParams.builder()
        .model(model)
        .addUserMessage("Where is order A-42?")
        .addTool(lookupOrder)
    val choice = client.chat().completions().create(params.build()).choicesOrThrow().first()
    val message = choice.messageOrThrow()
    val calls = message.toolCalls().getOrNull().orEmpty()
    check(choice.finishReason().getOrNull() == ChatCompletion.Choice.FinishReason.TOOL_CALLS && calls.size == 1) {
        "Expected one shipment lookup"
    }

    val call = calls.single().asFunction()
    val function = call.functionOrThrow()
    check(function.nameOrThrow() == "lookup_order") { "Unexpected tool" }
    val arguments = Json.parseToJsonElement(function.argumentsOrThrow()).jsonObject
    val orderId = checkNotNull(arguments["orderId"]?.jsonPrimitive?.takeIf { it.isString }?.content) { "Invalid order ID" }

    val result = ChatCompletionToolMessageParam.builder()
        .toolCallId(call.idOrThrow())
        .content(JsonObject(lookup(orderId).mapValues { JsonPrimitive(it.value) }).toString())
        .build()
    val second = client.chat().completions().create(params.addMessage(message).addMessage(result).build())
    return second.choicesOrThrow().first().messageOrThrow().content().orElseThrow()
}
// snips-end: blog_shipment

// snips-start: blog_shipment_test
class ShipmentWorkflowKotlinTest {
    @Test
    fun `looks up the requested order`(): Unit = runBlocking {
        Mokksy.shared().scope().use { mokksy ->
            val client = OpenAIOkHttpClient.builder()
                .apiKey("test-key").baseUrl("${mokksy.baseUrl()}/v1")
                .maxRetries(0).timeout(Duration.ofSeconds(5))
                .build()
            val shipmentModel = "shipment-test"
            val first = mokksy.openai.chat { model = shipmentModel; userMessageContains("A-42") }
                .once() reply { toolCall("lookup_order", mapOf("orderId" to "A-42"), "call-shipment") }
            val followUp = mokksy.openai.chat { model = shipmentModel; toolResultContains("out for delivery") }
                .replyText("Order A-42 is out for delivery.")

            val lookedUp = mutableListOf<String>()
            val answer = answerShipment(client, shipmentModel) { id ->
                lookedUp += id
                mapOf("status" to "out for delivery")
            }

            lookedUp shouldContainExactly listOf("A-42")
            answer shouldBe "Order A-42 is out for delivery."
            first.verify(1)
            followUp.verify(1)
            first.requests().single().body("/tools/0/function/name") shouldBe JsonPrimitive("lookup_order")
            val request = followUp.requests().single()
            request.body("/messages/1/tool_calls/0/id") shouldBe JsonPrimitive("call-shipment")
            request.body("/messages/2/tool_call_id") shouldBe JsonPrimitive("call-shipment")
            request.body("/messages/2/content") shouldBe JsonPrimitive("""{"status":"out for delivery"}""")
        }
    }
}
// snips-end: blog_shipment_test
