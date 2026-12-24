import assert from "node:assert/strict";
import { after, test } from "node:test";
import { MokksyClient, MokksyServer } from "@mokksy/mokksy";

const server = await MokksyServer.start();
const mokksy = new MokksyClient(server.baseUrl);
after(() => server.close());

// snips-start: ts_gemini_api_key
import { GoogleGenAI } from "@google/genai";

const client = new GoogleGenAI({
  apiKey: "test-key",
  httpOptions: { baseUrl: mokksy.baseUrl },
});
const model = "gemini-2.0-flash";

await mokksy.gemini(model).userMessageContains("say hello").replyText("Hello!");
const result = await client.models.generateContent({ model, contents: "Just say hello" });
console.log(result.text); // Hello!
// snips-end: ts_gemini_api_key

test("API key", async () => {
  // [GEMINI-1, GEMINI-3]
  assert.equal(result.text, "Hello!");
});

test("API version", async () => {
  // [GEMINI-1]
// snips-start: ts_gemini_api_version
await mokksy.gemini("gemini-2.0-flash", "v1beta").replyText("Hello!");
// snips-end: ts_gemini_api_version
});
