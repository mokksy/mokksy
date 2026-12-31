import assert from "node:assert/strict";
import { after, test } from "node:test";
import { Mokksy, MokksyServer } from "@mokksy/mokksy";

const server = await MokksyServer.start();
const mokksy = new Mokksy(server.baseUrl);
after(() => server.close());

// snips-start: ts_anthropic_client
import Anthropic from "@anthropic-ai/sdk";

const client = new Anthropic({
  apiKey: "test-key",
  baseURL: mokksy.baseUrl,
});
// snips-end: ts_anthropic_client

test("messages", async () => {
  // [SRV-82]
// snips-start: ts_anthropic_messages
await mokksy.anthropic.messages()
  .model("claude-sonnet-4-5")
  .userMessageContains("say 'Hello!'")
  .replyText("Hello!");

const message = await client.messages.create({
  model: "claude-sonnet-4-5",
  max_tokens: 100,
  messages: [{ role: "user", content: "Just say 'Hello!'" }],
});
const text = message.content.find((part) => part.type === "text");
console.log(text?.text); // Hello!
// snips-end: ts_anthropic_messages
  assert.equal(text?.text, "Hello!");
});

test("stream and errors", async () => {
  // [SRV-82, CLIENT-23]
// snips-start: ts_anthropic_stream
await mokksy.anthropic.messages()
  .userMessageContains("count")
  .replyStream(["One", ", two", ", three"], { chunkDelayMs: 50 });
// snips-end: ts_anthropic_stream

// snips-start: ts_anthropic_errors
await mokksy.anthropic.messages().userMessageContains("boom")
  .replyError(529, { type: "overloaded_error", message: "Overloaded" });
// snips-end: ts_anthropic_errors
});
