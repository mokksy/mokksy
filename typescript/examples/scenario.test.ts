import assert from "node:assert/strict";
import OpenAI from "openai";
import { test } from "./mokksy.ts";

test("rate limited once, then answers, and calls a tool for another prompt", async (mokksy) => {
  // [CLIENT-116]
  const tallinn = () => mokksy.openai.chat().model("gpt-4o").userMessageContains("Tallinn");
  await tallinn().once().replyError(429, { message: "Slow down", retryAfterMs: 1_000 });
  const answer = await tallinn().replyText("Snowy");
  await mokksy.openai.chat().model("gpt-4o").userMessageContains("weather")
    .reply({ toolCall: { name: "get_weather", arguments: { city: "Tallinn" } } });
  const openai = new OpenAI({ baseURL: `${mokksy.baseUrl}/v1`, apiKey: "test-key", maxRetries: 0 });
  const ask = async (content: string) =>
    (await openai.chat.completions.create({ model: "gpt-4o", messages: [{ role: "user", content }] })).choices[0].message;

  await assert.rejects(ask("How is Tallinn?"), (e) =>
    e instanceof OpenAI.RateLimitError && e.message === "429 Slow down" && e.headers.get("retry-after") === "1");
  assert.equal((await ask("How is Tallinn?")).content, "Snowy");
  const [call] = (await ask("What is the weather?")).tool_calls ?? [];
  assert.ok(call?.type === "function");
  assert.equal(call.function.name, "get_weather");
  assert.deepEqual(JSON.parse(call.function.arguments), { city: "Tallinn" });
  await answer.verify(1);
});
