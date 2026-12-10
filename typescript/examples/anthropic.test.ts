import { test } from "node:test";
import assert from "node:assert/strict";
import Anthropic from "@anthropic-ai/sdk";
import { mokksy } from "./mokksy.ts";

const anthropic = new Anthropic({ baseURL: mokksy.baseUrl, apiKey: "test-key", maxRetries: 0 });

test("message", async () => {
  await mokksy.anthropicMessages().userMessageContains("say hello").replyText("Hello!");

  const message = await anthropic.messages.create({
    model: "claude-sonnet-4-5",
    max_tokens: 100,
    messages: [{ role: "user", content: "Please say hello" }],
  });

  assert.equal(message.content[0].type === "text" && message.content[0].text, "Hello!");
});

test("streaming message", async () => {
  await mokksy.anthropicMessages().userMessageContains("count").replyStream(["1", "2", "3"]);

  const text = await anthropic.messages
    .stream({ model: "claude-sonnet-4-5", max_tokens: 100, messages: [{ role: "user", content: "count" }] })
    .finalText();

  assert.equal(text, "123");
});

test("tool call", async () => {
  await mokksy.anthropicMessages().userMessageContains("weather").toolCall("get_weather", { city: "Tallinn" })
    .replyToolCalls();

  const message = await anthropic.messages.create({
    model: "claude-sonnet-4-5",
    max_tokens: 100,
    messages: [{ role: "user", content: "weather" }],
  });

  assert.equal(message.stop_reason, "tool_use");
  const [block] = message.content;
  assert.ok(block.type === "tool_use");
  assert.equal(block.name, "get_weather");
  assert.deepEqual(block.input, { city: "Tallinn" });
});
