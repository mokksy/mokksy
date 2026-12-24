import assert from "node:assert/strict";
import { after, test } from "node:test";
import { MokksyClient, MokksyServer } from "@mokksy/mokksy";

const server = await MokksyServer.start();
const mokksy = new MokksyClient(server.baseUrl);
after(() => server.close());

// snips-start: ts_gemini_vertex_client
import { GoogleGenAI } from "@google/genai";
import { OAuth2Client } from "google-auth-library";

const authClient = new OAuth2Client({
  credentials: { access_token: "dummy-token", expiry_date: Date.now() + 3_600_000 },
});
const client = new GoogleGenAI({
  vertexai: true,
  project: "my-project",
  location: "us-central1",
  googleAuthOptions: { authClient },
  httpOptions: { baseUrl: mokksy.baseUrl },
});
// snips-end: ts_gemini_vertex_client

test("Vertex AI", async () => {
  // [GEMINI-2, GEMINI-3]
// snips-start: ts_gemini_vertex
const model = "gemini-2.0-flash";
const vertex = { project: "my-project", location: "us-central1" };
await mokksy.gemini(model, undefined, vertex).userMessageContains("say 'Hello!'").replyText("Hello!");

const response = await client.models.generateContent({ model, contents: "Just say 'Hello!'" });
console.log(response.text); // Hello!
// snips-end: ts_gemini_vertex
  assert.equal(response.text, "Hello!");
});

test("streaming", async () => {
  // [GEMINI-2, GEMINI-3]
// snips-start: ts_gemini_stream
const model = "gemini-2.0-flash";
const vertex = { project: "my-project", location: "us-central1" };
await mokksy.gemini(model, undefined, vertex)
  .userMessageContains("count")
  .delayBetweenChunks(50)
  .replyStream(["One", ", two", ", three"]);

const stream = await client.models.generateContentStream({ model, contents: "count to three" });
for await (const chunk of stream) {
  process.stdout.write(chunk.text ?? "");
}
// snips-end: ts_gemini_stream
});
