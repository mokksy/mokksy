import assert from "node:assert/strict";
import { afterEach, beforeEach, test } from "node:test";
import { MokksyClient, MokksyServer } from "@mokksy/mokksy";

const server = await MokksyServer.start();
const root = new MokksyClient(server.baseUrl);
let mokksy: MokksyClient;

beforeEach(() => {
  mokksy = root.scope();
});
afterEach(() => mokksy.reset());
test.after(() => server.close());

const post = async (path: string, body: object) => {
  const response = await fetch(`${mokksy.baseUrl}${path}`, {
    method: "POST",
    headers: { "content-type": "application/json" },
    body: JSON.stringify(body),
  });
  return (await response.json()) as any;
};
const question = { contents: [{ role: "user", parts: [{ text: "Weather in Tallinn?" }] }] };

test("function calling", async () => {
  // [GEMINI-4, GEMINI-10]
// snips-start: ts_gemini_function_calling
const model = "gemini-2.0-flash";
await mokksy.gemini(model).replyFunctionCalls({ name: "get_weather", args: { city: "Tallinn" } });
// wins once the history holds the result of the function
await mokksy.gemini(model).toolResult("get_weather").replyText("It is sunny.");

const call = await post(`/v1/models/${model}:generateContent`, question);
const answer = await post(`/v1/models/${model}:generateContent`, {
  contents: [
    ...question.contents,
    call.candidates[0].content,
    { role: "user", parts: [{ functionResponse: { name: "get_weather", response: { sky: "sunny" } } }] },
  ],
});

assert.equal(call.candidates[0].content.parts[0].functionCall.name, "get_weather");
assert.equal(answer.candidates[0].content.parts[0].text, "It is sunny.");
// snips-end: ts_gemini_function_calling
});

test("blocked prompt and token count", async () => {
  // [GEMINI-7, GEMINI-10]
// snips-start: ts_gemini_blocked
const model = "gemini-2.0-flash";
await mokksy.gemini(model).safetyRating("HARM_CATEGORY_HARASSMENT", "HIGH").replyBlocked("SAFETY");
await mokksy.gemini(model).replyTokenCount(1234);

const blocked = await post(`/v1/models/${model}:generateContent`, question);
const count = await post(`/v1/models/${model}:countTokens`, question);

assert.equal(blocked.candidates, undefined);
assert.equal(blocked.promptFeedback.blockReason, "SAFETY");
assert.equal(count.totalTokens, 1234);
// snips-end: ts_gemini_blocked
});

test("embeddings on Vertex AI", async () => {
  // [GEMINI-2, GEMINI-9, GEMINI-11]
// snips-start: ts_gemini_embeddings
const model = "gemini-embedding-001";
const vertex = { project: "my-project", location: "us-central1" };
await mokksy.geminiEmbed(model, undefined, vertex).taskType("RETRIEVAL_QUERY").replyEmbeddings([0.25, 0.5]);

const path = `/v1beta1/projects/my-project/locations/us-central1/publishers/google/models/${model}:embedContent`;
const response = await post(path, {
  content: { parts: [{ text: "Tallinn" }] },
  embedContentConfig: { taskType: "RETRIEVAL_QUERY" },
});

assert.deepEqual(response.embedding.values, [0.25, 0.5]);
// snips-end: ts_gemini_embeddings
});
