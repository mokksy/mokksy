import assert from "node:assert/strict";
import { after, test } from "node:test";
import { MokksyClient, MokksyServer } from "@mokksy/mokksy";

const server = await MokksyServer.start();
const mokksy = new MokksyClient(server.baseUrl);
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
await mokksy.anthropicMessages()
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
await mokksy.anthropicMessages()
  .userMessageContains("count")
  .delayBetweenChunks(50)
  .replyStream(["One", ", two", ", three"]);
// snips-end: ts_anthropic_stream

// snips-start: ts_anthropic_errors
const error = { type: "overloaded_error", message: "Overloaded" };
await mokksy.anthropicMessages().userMessageContains("boom")
  .replyError(529, JSON.stringify({ type: "error", error }));
// snips-end: ts_anthropic_errors
});
