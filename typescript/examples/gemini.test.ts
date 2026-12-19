import assert from "node:assert/strict";
import { ApiError, FinishReason, GoogleGenAI } from "@google/genai";
import { test } from "./mokksy.ts";

const geminiAt = (baseUrl: string, timeout?: number) =>
  // explicit v1 (the SDK default) so a GOOGLE_GENAI_API_VERSION override cannot move requests off the v1 stubs
  new GoogleGenAI({ apiKey: "test-key", apiVersion: "v1", httpOptions: { baseUrl, timeout } });
const newModel = () => `gemini-${crypto.randomUUID()}`;
const weatherCall = { name: "get_weather", args: { city: "Tallinn" } };

test("generateContent text, finish reason and matching", async (mokksy) => {
  // [SRV-87, CLIENT-29]
  const gemini = geminiAt(mokksy.baseUrl);
  const model = newModel();
  await mokksy.gemini(model).temperature(0.5).topP(0.25).topK(40).seed(42).maxOutputTokens(100)
    .systemMessageContains("pirate").userMessageContains("hello").replyText("Hello!");

  const response = await gemini.models.generateContent({
    model, contents: "say hello",
    config: { systemInstruction: "Talk like a pirate", temperature: 0.5, topP: 0.25, topK: 40, seed: 42, maxOutputTokens: 100 },
  });

  assert.equal(response.text, "Hello!");
  assert.equal(response.candidates?.[0].finishReason, FinishReason.STOP);
  assert.equal(response.modelVersion, model);
});

test("a custom finish reason surfaces as the SDK enum", async (mokksy) => {
  // [SRV-87, CLIENT-29]
  const gemini = geminiAt(mokksy.baseUrl);
  const model = newModel();
  await mokksy.gemini(model).finishReason("MAX_TOKENS").replyText("Cut o");

  const response = await gemini.models.generateContent({ model, contents: "hi" });

  assert.equal(response.candidates?.[0].finishReason, FinishReason.MAX_TOKENS);
});

test("streams text across chunks, then an empty chunk with the finish reason", async (mokksy) => {
  // [SRV-87, CLIENT-29]
  const gemini = geminiAt(mokksy.baseUrl);
  const model = newModel();
  await mokksy.gemini(model).delayBetweenChunks(5).replyStream(["1", "2", "3"]);

  const texts: string[] = [];
  const finishes: (string | undefined)[] = [];
  for await (const part of await gemini.models.generateContentStream({ model, contents: "count" })) {
    texts.push(part.text ?? "");
    finishes.push(part.candidates?.[0]?.finishReason);
  }

  assert.deepEqual(texts, ["1", "2", "3", ""]);
  assert.deepEqual(finishes, [undefined, undefined, undefined, FinishReason.STOP]);
});

test("usageMetadata counts request and reply words", async (mokksy) => {
  // [SRV-130, CLIENT-29]
  const gemini = geminiAt(mokksy.baseUrl);
  const model = newModel();
  await mokksy.gemini(model).replyText("Hello there world");

  const response = await gemini.models.generateContent({ model, contents: "say hello now" });

  assert.deepEqual(
    [response.usageMetadata?.promptTokenCount, response.usageMetadata?.candidatesTokenCount, response.usageMetadata?.totalTokenCount],
    [3, 3, 6],
  );
});

test("generateContent returns a function call", async (mokksy) => {
  // [SRV-78, CLIENT-29]
  const gemini = geminiAt(mokksy.baseUrl);
  const model = newModel();
  await mokksy.gemini(model).replyFunctionCalls(weatherCall);

  const response = await gemini.models.generateContent({ model, contents: "weather?" });

  assert.deepEqual(response.functionCalls?.map((c) => [c.name, c.args]), [["get_weather", { city: "Tallinn" }]]);
  assert.equal(response.text, undefined);
  assert.equal(response.candidates?.[0].finishReason, FinishReason.STOP);
});

test("a stream sends the function call in its final chunk", async (mokksy) => {
  // [SRV-78, CLIENT-29]
  const gemini = geminiAt(mokksy.baseUrl);
  const model = newModel();
  await mokksy.gemini(model).replyStream(["Checking"], { functionCalls: [weatherCall] });

  const calls: unknown[] = [];
  const texts: (string | undefined)[] = [];
  const finishes: (string | undefined)[] = [];
  for await (const part of await gemini.models.generateContentStream({ model, contents: "weather?" })) {
    texts.push(part.text);
    finishes.push(part.candidates?.[0].finishReason);
    calls.push(...(part.functionCalls ?? []).map((c) => [c.name, c.args]));
  }

  assert.deepEqual(texts, ["Checking", undefined], "the final chunk carries the call instead of empty text");
  assert.deepEqual(finishes, [undefined, FinishReason.STOP]);
  assert.deepEqual(calls, [["get_weather", { city: "Tallinn" }]]);
});

test("chat sends the latest user message", async (mokksy) => {
  // [SRV-87, CLIENT-29]
  const gemini = geminiAt(mokksy.baseUrl);
  const model = newModel();
  await mokksy.gemini(model).userMessageContains("second").replyText("2nd");
  const chat = gemini.chats.create({ model, history: [{ role: "user", parts: [{ text: "first" }] }, { role: "model", parts: [{ text: "1st" }] }] });

  const response = await chat.sendMessage({ message: "second" });

  assert.equal(response.text, "2nd");
});

for (const [status, code] of [[400, "INVALID_ARGUMENT"], [429, "RESOURCE_EXHAUSTED"], [500, "INTERNAL"]] as const) {
  test(`HTTP ${status} becomes ApiError`, async (mokksy) => {
    // [SRV-73, CLIENT-29, CLIENT-23]
    const gemini = geminiAt(mokksy.baseUrl);
    const model = newModel();
    await mokksy.gemini(model).replyError(status, JSON.stringify({ error: { code: status, message: "nope", status: code } }));

    await assert.rejects(
      gemini.models.generateContent({ model, contents: "hi" }),
      (e) => e instanceof ApiError && e.status === status && e.message.includes("nope"),
    );
  });
}

test("a reply slower than the SDK timeout aborts with AbortError", async (mokksy) => {
  // [SRV-70, CLIENT-29]
  const model = newModel();
  const s = mokksy.scope();
  try {
    await s.gemini(model).delay(300).replyText("too late");

    await assert.rejects(geminiAt(s.baseUrl, 50).models.generateContent({ model, contents: "hi" }), { name: "AbortError" });
  } finally {
    await s.reset();
  }
});
