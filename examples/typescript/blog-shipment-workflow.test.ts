// [SRV-80]
// snips-start: blog_shipment
import assert from "node:assert/strict";
import { test } from "node:test";
import OpenAI from "openai";
import { Mokksy } from "@mokksy/mokksy";

async function answerShipment(
  client: OpenAI,
  model: string,
  lookup: (orderId: string) => { status: string },
) {
  const user = { role: "user" as const, content: "Where is order A-42?" };
  const tools: OpenAI.ChatCompletionTool[] = [{
    type: "function",
    function: {
      name: "lookup_order",
      description: "Look up a shipment by order ID",
      parameters: {
        type: "object", properties: { orderId: { type: "string" } },
        required: ["orderId"], additionalProperties: false,
      },
    },
  }];
  const first = await client.chat.completions.create({ model, messages: [user], tools });
  const choice = first.choices[0];
  const calls = choice.message.tool_calls;
  if (choice.finish_reason !== "tool_calls" || calls?.length !== 1) {
    throw new Error("Expected one shipment lookup");
  }

  const [call] = calls;
  if (call.type !== "function" || call.function.name !== "lookup_order") {
    throw new Error("Unexpected tool");
  }
  const args = JSON.parse(call.function.arguments);
  if (typeof args?.orderId !== "string") throw new Error("Invalid order ID");

  const result = await client.chat.completions.create({
    model,
    messages: [
      user,
      choice.message,
      { role: "tool", tool_call_id: call.id, content: JSON.stringify(lookup(args.orderId)) },
    ],
  });
  return result.choices[0].message.content;
}
// snips-end: blog_shipment

// snips-start: blog_shipment_test
test("looks up the requested order and returns the result under the same call ID", async () => {
  const mokksy = await Mokksy.start();
  try {
    const client = new OpenAI({
      baseURL: `${mokksy.baseUrl}/v1`, apiKey: "test-key", maxRetries: 0, timeout: 5_000,
    });
    const model = "shipment-test";
    const first = await mokksy.openai.chat().model(model).userMessageContains("A-42")
      .once().reply({ toolCall: { name: "lookup_order", arguments: { orderId: "A-42" }, id: "call-shipment" } });
    const followUp = await mokksy.openai.chat().model(model).toolResultContains("out for delivery")
      .replyText("Order A-42 is out for delivery.");

    const lookedUp: string[] = [];
    const answer = await answerShipment(client, model, (id) => {
      lookedUp.push(id);
      return { status: "out for delivery" };
    });

    assert.deepEqual(lookedUp, ["A-42"]);
    assert.equal(answer, "Order A-42 is out for delivery.");
    await first.verify(1);
    await followUp.verify(1);
    const [initial] = await first.requests();
    assert.equal(initial.body("/tools/0/function/name"), "lookup_order");
    const [request] = await followUp.requests();
    assert.equal(request.body("/messages/1/tool_calls/0/id"), "call-shipment");
    assert.deepEqual(request.body("/messages/2"), {
      role: "tool", tool_call_id: "call-shipment", content: '{"status":"out for delivery"}',
    });
  } finally {
    await mokksy.close();
  }
});
// snips-end: blog_shipment_test
