import { test } from "node:test";
import assert from "node:assert/strict";
import OpenAI from "openai";
import { mokksy } from "./mokksy.ts";

const openai = new OpenAI({ baseURL: `${mokksy.baseUrl}/v1`, apiKey: "test-key", maxRetries: 0 });

test("chat completion", async () => {
  await mokksy.openaiChat().model("gpt-4o-mini").userMessageContains("say hello").replyText("Hello!");

  const completion = await openai.chat.completions.create({
    model: "gpt-4o-mini",
    messages: [{ role: "user", content: "Please say hello" }],
  });

  assert.equal(completion.choices[0].message.content, "Hello!");
});

test("streaming chat completion", async () => {
  await mokksy.openaiChat().userMessageContains("count").delayBetweenChunks(5).replyStream(["1", "2", "3"]);

  const stream = await openai.chat.completions.create({
    model: "gpt-4o-mini",
    messages: [{ role: "user", content: "count to three" }],
    stream: true,
  });
  let text = "";
  for await (const chunk of stream) text += chunk.choices[0]?.delta?.content ?? "";

  assert.equal(text, "123");
});

test("rate limit error", async () => {
  await mokksy.openaiChat().userMessageContains("too fast")
    .replyError(429, JSON.stringify({ error: { message: "Slow down", type: "rate_limit_error" } }));

  await assert.rejects(
    openai.chat.completions.create({ model: "gpt-4o-mini", messages: [{ role: "user", content: "too fast" }] }),
    OpenAI.RateLimitError,
  );
});

test("embeddings, registered as a JSON stub", async () => {
  await mokksy.register({
    method: "POST",
    path: "/v1/embeddings",
    respond: { kind: "openai.embeddings", embeddings: [[0.25, 0.5]] },
  });

  const result = await openai.embeddings.create({ model: "text-embedding-3-small", input: "fox", encoding_format: "float" });

  assert.deepEqual(result.data[0].embedding, [0.25, 0.5]);
});

test("scopes keep identical stubs apart", async () => {
  const [a, b] = [mokksy.scope(), mokksy.scope()];
  const stubA = await a.openaiChat().header("authorization", "Bearer test-key").replyText("A");
  await b.openaiChat().replyText("B");
  const ask = async (scope: typeof a) => {
    const client = new OpenAI({ baseURL: `${scope.baseUrl}/v1`, apiKey: "test-key", maxRetries: 0 });
    const reply = await client.chat.completions.create({ model: "gpt-4o", messages: [{ role: "user", content: "hi" }] });
    return reply.choices[0].message.content;
  };

  assert.deepEqual(await Promise.all([ask(a), ask(b)]), ["A", "B"]);
  assert.equal((await a.requests(stubA)).length, 1);
  await a.verifyNoUnexpectedRequests();
  await Promise.all([a.reset(), b.reset()]);
});
