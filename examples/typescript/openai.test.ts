import assert from "node:assert/strict";
import { after, test } from "node:test";
import { Mokksy, MokksyServer } from "@mokksy/mokksy";

const server = await MokksyServer.start();
const mokksy = new Mokksy(server.baseUrl);
after(() => server.close());

// snips-start: ts_openai_client
import OpenAI from "openai";

const client = new OpenAI({
  apiKey: "test-key",
  baseURL: `${mokksy.baseUrl}/v1`,
});
// snips-end: ts_openai_client

test("chat", async () => {
  // [SRV-80]
// snips-start: ts_openai_chat
await mokksy.openai.chat()
  .model("gpt-6-luna")
  .userMessageContains("say 'Hello!'")
  .replyText("Hello!");

const result = await client.chat.completions.create({
  model: "gpt-6-luna",
  messages: [{ role: "user", content: "Just say 'Hello!'" }],
});
console.log(result.choices[0].message.content); // Hello!
// snips-end: ts_openai_chat
  assert.equal(result.choices[0].message.content, "Hello!");
});

test("streaming", async () => {
  // [SRV-80, SRV-71]
// snips-start: ts_openai_stream
await mokksy.openai.chat()
  .userMessageContains("count")
  .replyStream(["One", ", two", ", three"], { chunkDelayMs: 50 });

const stream = await client.chat.completions.create({
  model: "gpt-6-luna",
  messages: [{ role: "user", content: "count to three" }],
  stream: true,
});
for await (const chunk of stream) {
  process.stdout.write(chunk.choices[0]?.delta.content ?? "");
}
// snips-end: ts_openai_stream
});

test("other endpoints", async () => {
  // [CLIENT-20, CLIENT-23]
// snips-start: ts_openai_errors
await mokksy.openai.chat().userMessageContains("boom")
  .replyError(500, { message: "The server had an error", type: "server_error" });
// snips-end: ts_openai_errors

// snips-start: ts_openai_responses
await mokksy.openai.responses().userMessageContains("weather").replyText("Sunny");
// snips-end: ts_openai_responses

// snips-start: ts_openai_tool_calls
await mokksy.openai.responses()
  .userMessageContains("weather")
  .reply({ toolCall: { name: "get_weather", arguments: { city: "Tallinn" } } }); // streaming: replyStream([], ..)
// snips-end: ts_openai_tool_calls

// snips-start: ts_openai_embeddings
await mokksy.openai.embeddings().inputContains("fox").replyEmbeddings([0.1, 0.2, 0.3]);
// snips-end: ts_openai_embeddings

// snips-start: ts_openai_moderations
await mokksy.openai.moderations()
  .inputContains("attack")
  .reply({ flagged: true, category: { name: "violence", score: 0.98, inputTypes: ["text"] } });
// snips-end: ts_openai_moderations
});
