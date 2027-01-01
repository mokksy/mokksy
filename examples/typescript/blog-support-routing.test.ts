import assert from "node:assert/strict";
import { after, test } from "node:test";
import { Mokksy } from "@mokksy/mokksy";

const mokksy = await Mokksy.start();
after(() => mokksy.close());

test("suggests a queue for a billing ticket", async () => {
  // [SRV-80]
// snips-start: blog_routing
await mokksy.openai.chat()
  .model("support-routing-test")
  .userMessageContains("I was charged twice.")
  .replyText('{"queue":"billing"}');
// snips-end: blog_routing

  const response = await fetch(`${mokksy.baseUrl}/v1/chat/completions`, {
    method: "POST",
    headers: { "content-type": "application/json" },
    body: JSON.stringify({ model: "support-routing-test", messages: [{ role: "user", content: "I was charged twice." }] }),
  });
  const completion = (await response.json()) as any;
  assert.equal(completion.choices[0].message.content, '{"queue":"billing"}');
});
