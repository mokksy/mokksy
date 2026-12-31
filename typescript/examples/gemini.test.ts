import assert from "node:assert/strict";
import { ApiError, FinishReason, GoogleGenAI } from "@google/genai";
import { OAuth2Client } from "google-auth-library";
import { test } from "./mokksy.ts";
import type { MokksyScope } from "@mokksy/mokksy";

const geminiAt = (baseUrl: string, timeout?: number) =>
  // explicit v1 (the SDK default) so a GOOGLE_GENAI_API_VERSION override cannot move requests off the v1 stubs
  new GoogleGenAI({ apiKey: "test-key", apiVersion: "v1", httpOptions: { baseUrl, timeout } });
const newModel = () => `gemini-${crypto.randomUUID()}`;
const weather = { city: "Tallinn" };

test("generateContent text, finish reason and matching", async (mokksy) => {
  // [GEMINI-3, GEMINI-1]
  const gemini = geminiAt(mokksy.baseUrl);
  const model = newModel();
  await mokksy.gemini.generateContent().model(model).temperature(0.5).topP(0.25).topK(40).seed(42).maxOutputTokens(100)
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
  // [GEMINI-3, GEMINI-1]
  const gemini = geminiAt(mokksy.baseUrl);
  const model = newModel();
  await mokksy.gemini.generateContent().model(model).replyText("Cut o", { finishReason: "MAX_TOKENS" });

  const response = await gemini.models.generateContent({ model, contents: "hi" });

  assert.equal(response.candidates?.[0].finishReason, FinishReason.MAX_TOKENS);
});

test("streams text across chunks, then an empty chunk with the finish reason", async (mokksy) => {
  // [GEMINI-3, GEMINI-1]
  const gemini = geminiAt(mokksy.baseUrl);
  const model = newModel();
  await mokksy.gemini.generateContent().model(model).replyStream(["1", "2", "3"], { chunkDelayMs: 5 });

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
  // [SRV-130, GEMINI-1]
  const gemini = geminiAt(mokksy.baseUrl);
  const model = newModel();
  await mokksy.gemini.generateContent().model(model).replyText("Hello there world");

  const response = await gemini.models.generateContent({ model, contents: "say hello now" });

  assert.deepEqual(
    [response.usageMetadata?.promptTokenCount, response.usageMetadata?.candidatesTokenCount, response.usageMetadata?.totalTokenCount],
    [3, 3, 6],
  );
});

test("generateContent returns a function call", async (mokksy) => {
  // [GEMINI-4, GEMINI-1]
  const gemini = geminiAt(mokksy.baseUrl);
  const model = newModel();
  await mokksy.gemini.generateContent().model(model).reply({ toolCall: { name: "get_weather", arguments: weather } });

  const response = await gemini.models.generateContent({ model, contents: "weather?" });

  assert.deepEqual(response.functionCalls?.map((c) => [c.name, c.args]), [["get_weather", { city: "Tallinn" }]]);
  assert.equal(response.text, undefined);
  assert.equal(response.candidates?.[0].finishReason, FinishReason.STOP);
});

test("a stream sends the function call in its final chunk", async (mokksy) => {
  // [GEMINI-4, GEMINI-1]
  const gemini = geminiAt(mokksy.baseUrl);
  const model = newModel();
  await mokksy.gemini.generateContent().model(model).replyStream(["Checking"], { toolCall: { name: "get_weather", arguments: weather } });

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
  // [GEMINI-3, GEMINI-1]
  const gemini = geminiAt(mokksy.baseUrl);
  const model = newModel();
  await mokksy.gemini.generateContent().model(model).userMessageContains("second").replyText("2nd");
  const chat = gemini.chats.create({ model, history: [{ role: "user", parts: [{ text: "first" }] }, { role: "model", parts: [{ text: "1st" }] }] });

  const response = await chat.sendMessage({ message: "second" });

  assert.equal(response.text, "2nd");
});

for (const [status, code] of [[400, "INVALID_ARGUMENT"], [429, "RESOURCE_EXHAUSTED"], [500, "INTERNAL"]] as const) {
  test(`HTTP ${status} becomes ApiError`, async (mokksy) => {
    // [SRV-73, GEMINI-1, CLIENT-23]
    const gemini = geminiAt(mokksy.baseUrl);
    const model = newModel();
    await mokksy.gemini.generateContent().model(model).replyError(status, { message: "nope", type: code });

    await assert.rejects(
      gemini.models.generateContent({ model, contents: "hi" }),
      (e) => e instanceof ApiError && e.status === status && e.message.includes("nope"),
    );
  });
}

test("a reply slower than the SDK timeout aborts with AbortError", async (mokksy) => {
  // [SRV-70, GEMINI-1]
  const model = newModel();
  await mokksy.gemini.generateContent().model(model).replyText("too late", { delayMs: 300 });

  await assert.rejects(geminiAt(mokksy.baseUrl, 50).models.generateContent({ model, contents: "hi" }), { name: "AbortError" });
});

const project = "test-project";
const location = "us-central1";
const dummyAuth = () =>
  new OAuth2Client({ credentials: { access_token: "dummy", expiry_date: Date.now() + 3_600_000 } });
const on = (mokksy: MokksyScope, vertex: { project: string; location: string } | undefined) =>
  vertex ? mokksy.gemini.vertex(vertex.project, vertex.location) : mokksy.gemini;
const variants = [
  { name: "Developer API", vertex: undefined, at: (url: string) => geminiAt(url) },
  {
    name: "Vertex AI",
    vertex: { project, location },
    at: (url: string) =>
      new GoogleGenAI({
        vertexai: true, project, location, apiVersion: "v1beta1", httpOptions: { baseUrl: url },
        // `@google/genai` may bring its own copy of google-auth-library, whose types differ
        googleAuthOptions: { authClient: dummyAuth() as never },
      }),
  },
];

// Other ids are either multimodal, which merges a list into one input, or call `:predict` on Vertex AI.
const embedModel = () => `gemini-embedding-001-${crypto.randomUUID()}`;

for (const { name, vertex, at } of variants) {
  test(`${name}: a function result selects the follow-up reply`, async (mokksy) => {
    // [GEMINI-10, GEMINI-1, GEMINI-2]
    const model = newModel();
    await on(mokksy, vertex).generateContent().model(model).reply({ toolCall: { name: "get_weather", arguments: weather } });
    await on(mokksy, vertex).generateContent().model(model)
      .toolResult("get_weather").toolResultContains("sunny").replyText("It is sunny.");
    const chat = at(mokksy.baseUrl).chats.create({ model });

    const first = await chat.sendMessage({ message: "weather?" });
    const second = await chat.sendMessage({
      message: { functionResponse: { name: "get_weather", response: { sky: "sunny" } } },
    });

    assert.equal(first.functionCalls?.[0].name, "get_weather");
    assert.equal(second.text, "It is sunny.");
  });

  test(`${name}: structured output, usage, safety and raw parts`, async (mokksy) => {
    // [GEMINI-10, GEMINI-6, GEMINI-8, GEMINI-2]
    const model = newModel();
    await on(mokksy, vertex).generateContent().model(model)
      .body("/generationConfig/responseMimeType", "application/json")
      .replyText('{"city":"Tallinn"}', {
        usage: { cachedContentTokenCount: 2, thoughtsTokenCount: 12 }, finishReason: "SAFETY",
        safetyRating: { category: "HARM_CATEGORY_HARASSMENT", probability: "HIGH" },
        part: { inlineData: { mimeType: "image/png", data: "AA==" }, thoughtSignature: "c2ln" },
      });

    const response = await at(mokksy.baseUrl).models.generateContent({
      model, contents: "say hello now", config: { responseMimeType: "application/json" },
    });

    const candidate = response.candidates?.[0];
    const [image, json] = candidate?.content?.parts ?? [];
    assert.deepEqual(JSON.parse(json.text ?? ""), { city: "Tallinn" });
    assert.deepEqual([image.inlineData?.mimeType, image.thoughtSignature], ["image/png", "c2ln"]);
    assert.equal(candidate?.finishReason, FinishReason.SAFETY);
    assert.equal(candidate?.safetyRatings?.[0].probability, "HIGH");
    assert.equal(response.usageMetadata?.cachedContentTokenCount, 2);
    assert.equal(response.usageMetadata?.thoughtsTokenCount, 12);
  });

  test(`${name}: a blocked prompt has no candidates, buffered and streamed`, async (mokksy) => {
    // [GEMINI-10, GEMINI-7, GEMINI-2]
    const model = newModel();
    await on(mokksy, vertex).generateContent().model(model).reply({ blockReason: "SAFETY" });
    await on(mokksy, vertex).generateContent().model(model).replyStream([], { blockReason: "PROHIBITED_CONTENT" });
    const gemini = at(mokksy.baseUrl);

    const response = await gemini.models.generateContent({ model, contents: "hi" });
    const reasons: unknown[] = [];
    for await (const part of await gemini.models.generateContentStream({ model, contents: "hi" })) {
      reasons.push([part.candidates, part.promptFeedback?.blockReason]);
    }

    assert.equal(response.candidates, undefined);
    assert.equal(response.promptFeedback?.blockReason, "SAFETY");
    assert.deepEqual(reasons, [[undefined, "PROHIBITED_CONTENT"]]);
  });

  test(`${name}: countTokens`, async (mokksy) => {
    // [GEMINI-10, GEMINI-2]
    const model = newModel();
    await on(mokksy, vertex).countTokens().model(model).reply(1234);

    const response = await at(mokksy.baseUrl).models.countTokens({ model, contents: "hi" });

    assert.equal(response.totalTokens, 1234);
  });

  for (const inputs of [["first"], ["first", "second"]]) {
    test(`${name}: embeds ${inputs.length} input(s) with a task type and dimensions`, async (mokksy) => {
      // [GEMINI-11, GEMINI-9, GEMINI-2]
      const model = embedModel();
      const vectors = inputs.map((_, i) => [i, 0.5]);
      const [first, ...rest] = vectors;
      await on(mokksy, vertex).embedContent().model(model)
        .taskType("RETRIEVAL_QUERY").outputDimensionality(2).inputContains("first")
        .replyEmbeddings(first, ...rest);

      const response = await at(mokksy.baseUrl).models.embedContent({
        model, contents: inputs, config: { taskType: "RETRIEVAL_QUERY", outputDimensionality: 2 },
      });

      assert.deepEqual(response.embeddings?.map((e) => e.values), vectors);
    });
  }
}

for (const { name, vertex, at } of variants) {
  test(`${name}: an embed error beats a reply with the same filters`, async (mokksy) => {
    // [GEMINI-11, GEMINI-2]
    const model = embedModel();
    const stub = () => on(mokksy, vertex).embedContent().model(model).taskType("RETRIEVAL_QUERY");
    await stub().replyEmbeddings([1]);
    await stub().replyError(400, { message: "nope" });

    await assert.rejects(
      at(mokksy.baseUrl).models.embedContent({ model, contents: ["hi"], config: { taskType: "RETRIEVAL_QUERY" } }),
      (e) => e instanceof ApiError && e.status === 400,
    );
  });
}

test("one embed stub answers every route with the same conditions", async (mokksy) => {
  // [GEMINI-11, GEMINI-9]
  const model = embedModel();
  await mokksy.gemini.embedContent().model(model).taskType("RETRIEVAL_QUERY").inputContains("hi").replyEmbeddings([1]);
  const post = async (action: string, body: object) =>
    (await fetch(`${mokksy.baseUrl}/v1/models/${model}:${action}`, { method: "POST", body: JSON.stringify(body),
      headers: { "content-type": "application/json" } })).json();

  assert.deepEqual(await post("embedContent", { content: { parts: [{ text: "hi" }] }, taskType: "RETRIEVAL_QUERY" }), { embedding: { values: [1] } });
  assert.deepEqual(await post("batchEmbedContents", { requests: [{ content: { parts: [{ text: "hi" }] }, taskType: "RETRIEVAL_QUERY" }] }),
    { embeddings: [{ values: [1] }] });
  assert.deepEqual(await post("predict", { instances: [{ content: "hi", task_type: "RETRIEVAL_QUERY" }] }),
    { predictions: [{ embeddings: { values: [1] } }] });
});

test("Vertex AI: a text-embedding model calls predict", async (mokksy) => {
  // [GEMINI-11, GEMINI-9, GEMINI-2]
  const { vertex, at } = variants[1];
  const model = `text-embedding-005-${crypto.randomUUID()}`;
  await on(mokksy, vertex).embedContent().model(model).taskType("RETRIEVAL_QUERY").outputDimensionality(2)
    .replyEmbeddings([0, 0.5], [1, 0.5]);

  const response = await at(mokksy.baseUrl).models.embedContent({
    model, contents: ["first", "second"], config: { taskType: "RETRIEVAL_QUERY", outputDimensionality: 2 },
  });

  assert.deepEqual(response.embeddings?.map((e) => e.values), [[0, 0.5], [1, 0.5]]);
});

test("toolCall replies with a function call, and replyError also fails a stream", async (mokksy) => {
  // [CLIENT-24, CLIENT-36]
  const gemini = geminiAt(mokksy.baseUrl);
  const caller = `gemini-${crypto.randomUUID()}`;
  const broken = `gemini-${crypto.randomUUID()}`;
  await mokksy.gemini.generateContent().model(caller).reply({ toolCall: { name: "get_weather", arguments: weather, id: "call-1" } });
  await mokksy.gemini.generateContent().model(broken).replyError(400, { message: "bad" });

  const reply = await gemini.models.generateContent({ model: caller, contents: "hi" });

  assert.deepEqual(reply.functionCalls?.map(({ id, name, args }) => ({ id, name, args })),
    [{ id: "call-1", name: "get_weather", args: weather }]);
  await assert.rejects(gemini.models.generateContent({ model: broken, contents: "hi" }), { status: 400 });
  await assert.rejects(gemini.models.generateContentStream({ model: broken, contents: "hi" }), { status: 400 });
});

test("embed inputContains reads the input text, not the request metadata", async (mokksy) => {
  // [GEMINI-11]
  const gemini = geminiAt(mokksy.baseUrl);
  const model = embedModel();
  await mokksy.gemini.embedContent().model(model).replyEmbeddings([0]);
  await mokksy.gemini.embedContent().model(model).inputContains("user").replyEmbeddings([1]);
  const embed = (text: string) =>
    gemini.models.embedContent({ model, contents: [{ role: "user", parts: [{ text }] }] });

  assert.deepEqual((await embed("hello")).embeddings?.[0].values, [0]);
  assert.deepEqual((await embed("a user")).embeddings?.[0].values, [1]);
});

test("a gemini.error reply raises the SDK's ApiError", async (mokksy) => {
  // [SRV-187]
  const gemini = geminiAt(mokksy.baseUrl);
  const model = newModel();
  await mokksy.register({
    method: "POST", path: `/v1/models/${model}:generateContent`,
    reply: { kind: "gemini.error", status: 429, message: "Slow down" },
  });

  await assert.rejects(gemini.models.generateContent({ model, contents: "hi" }), (error) => {
    assert.ok(error instanceof ApiError);
    assert.equal(error.status, 429);
    assert.deepEqual(JSON.parse(error.message), {
      error: { code: 429, message: "Slow down", status: "RESOURCE_EXHAUSTED" },
    });
    return true;
  });
});
