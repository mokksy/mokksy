import assert from "node:assert/strict";
import { Ollama } from "ollama";
import { test } from "./mokksy.ts";

const newModel = () => `llama-${crypto.randomUUID()}`;
const userHi = [{ role: "user" as const, content: "hi" }];
const weather = { city: "Tallinn" };

test("chat text", async (mokksy) => {
  // [SRV-86, SRV-130]
  const ollama = new Ollama({ host: mokksy.baseUrl });
  const model = newModel();
  await mokksy.ollamaChat().model(model).userMessageContains("say hello").replyText("Hello there!");

  const response = await ollama.chat({
    model, messages: [{ role: "user", content: "Please say hello" }], stream: false,
  });

  assert.equal(response.model, model);
  assert.equal(response.message.content, "Hello there!");
  assert.equal(response.eval_count, 2);
  assert.equal(response.done, true);
  assert.equal(response.done_reason, "stop");
});

test("chat streams NDJSON ending in done", async (mokksy) => {
  // [SRV-86]
  const ollama = new Ollama({ host: mokksy.baseUrl });
  const model = newModel();
  await mokksy.ollamaChat().model(model).delayBetweenChunks(5).replyStream(["1", "2", "3"]);

  const parts = [];
  for await (const part of await ollama.chat({ model, messages: userHi, stream: true })) parts.push(part);

  assert.equal(parts.map((p) => p.message.content).join(""), "123");
  assert.equal(parts.at(-1)?.done, true);
});

test("overlapping stubs serve their own stream modes", async (mokksy) => {
  // [SRV-60]
  const ollama = new Ollama({ host: mokksy.baseUrl });
  const model = newModel();
  const options = { temperature: 0.5 };
  await mokksy.ollamaChat().model(model).userMessageContains("hi").temperature(options.temperature)
    .replyStream(["par", "ts"]);
  await mokksy.ollamaChat().model(model).replyText("whole");

  const whole = await ollama.chat({ model, messages: userHi, stream: false, options });
  let streamed = "";
  for await (const part of await ollama.chat({ model, messages: userHi, stream: true, options })) {
    streamed += part.message.content;
  }
  const omittedStream = await fetch(`${mokksy.baseUrl}/api/chat`, {
    method: "POST",
    headers: { "content-type": "application/json" },
    body: JSON.stringify({ model, messages: userHi, options }),
  });

  assert.equal(whole.message.content, "whole");
  assert.equal(streamed, "parts");
  assert.equal(omittedStream.status, 200);
  assert.match(omittedStream.headers.get("content-type") ?? "", /^application\/x-ndjson/);
  const lines = (await omittedStream.text()).trim().split("\n");
  assert.equal(lines.map(line => JSON.parse(line).message.content).join(""), "parts");
});

test("chat native tool call", async (mokksy) => {
  // [SRV-86, CLIENT-24]
  const ollama = new Ollama({ host: mokksy.baseUrl });
  const model = newModel();
  await mokksy.ollamaChat().model(model).toolCall("get_weather", weather).replyToolCalls();

  const { message } = await ollama.chat({ model, messages: userHi, stream: false });

  assert.ok(message.tool_calls);
  assert.equal(message.tool_calls[0].function.name, "get_weather");
  assert.deepEqual(message.tool_calls[0].function.arguments, weather);
});

test("chat streamed tool call arrives before the final line", async (mokksy) => {
  // [SRV-86]
  const ollama = new Ollama({ host: mokksy.baseUrl });
  const model = newModel();
  await mokksy.ollamaChat().model(model).toolCall("get_weather", weather).replyStream([]);

  const parts = [];
  for await (const part of await ollama.chat({ model, messages: userHi, stream: true })) parts.push(part);

  const call = parts.find((p) => p.message.tool_calls)?.message.tool_calls?.[0];
  assert.equal(call?.function.name, "get_weather");
  assert.deepEqual(call?.function.arguments, weather);
  assert.equal(parts.at(-1)?.done, true);
  assert.equal(parts.at(-1)?.message.tool_calls, undefined);
});

test("generate text", async (mokksy) => {
  // [SRV-86]
  const ollama = new Ollama({ host: mokksy.baseUrl });
  const model = newModel();
  await mokksy.ollamaGenerate().model(model).promptContains("sky").replyText("Blue");

  const response = await ollama.generate({ model, prompt: "Why is the sky blue?", stream: false });

  assert.equal(response.response, "Blue");
  assert.equal(response.done, true);
});

test("generate streams NDJSON ending in done", async (mokksy) => {
  // [SRV-86]
  const ollama = new Ollama({ host: mokksy.baseUrl });
  const model = newModel();
  await mokksy.ollamaGenerate().model(model).delayBetweenChunks(5).replyStream(["a", "b"]);

  const parts = [];
  for await (const part of await ollama.generate({ model, prompt: "x", stream: true })) parts.push(part);

  assert.equal(parts.map((p) => p.response).join(""), "ab");
  assert.equal(parts.at(-1)?.done, true);
});

test("embed", async (mokksy) => {
  // [SRV-86]
  const ollama = new Ollama({ host: mokksy.baseUrl });
  const model = newModel();
  await mokksy.ollamaEmbed().model(model).inputContains("fox").replyEmbeddings([0.25, 0.5], [0.75, 1]);

  const result = await ollama.embed({ model, input: ["quick fox", "lazy fox"] });

  assert.deepEqual(result.embeddings, [[0.25, 0.5], [0.75, 1]]);
});

for (const status of [404, 500]) {
  test(`HTTP ${status} becomes ResponseError`, async (mokksy) => {
    // [SRV-73, CLIENT-23]
    const ollama = new Ollama({ host: mokksy.baseUrl });
    const model = newModel();
    await mokksy.ollamaChat().model(model).replyError(status, '{"error":"model not found"}');

    await assert.rejects(ollama.chat({ model, messages: userHi, stream: false }),
      { name: "ResponseError", status_code: status, message: "model not found" });
  });
}

test("a reply slower than the client timeout raises TimeoutError", async (mokksy) => {
  // [SRV-70]
  const model = newModel();
  const s = mokksy.scope();
  try {
    await s.ollamaChat().model(model).delay(300).replyText("too late");
    const impatient = new Ollama({
      host: s.baseUrl,
      fetch: (u, init) => fetch(u, {
        ...init, signal: AbortSignal.any([init?.signal, AbortSignal.timeout(100)].filter(Boolean) as AbortSignal[]),
      }),
    });

    await assert.rejects(impatient.chat({ model, messages: userHi, stream: false }), { name: "TimeoutError" });
  } finally {
    await s.reset();
  }
});

test("matches a tool result by name and content", async (mokksy) => {
  // [CLIENT-67]
  const ollama = new Ollama({ host: mokksy.baseUrl });
  const model = newModel();
  await mokksy.ollamaChat().model(model).replyText("no result");
  await mokksy.ollamaChat().model(model).toolResult("get_weather").toolResultContains("sunny").replyText("It is sunny.");

  const ask = async (tool_name: string) => (await ollama.chat({
    model, stream: false, messages: [...userHi, { role: "tool", tool_name, content: "sunny" }],
  })).message.content;

  assert.equal(await ask("get_time"), "no result");
  assert.equal(await ask("get_weather"), "It is sunny.");
});

test("an ollama.error reply raises the SDK's ResponseError", async (mokksy) => {
  // [SRV-187]
  const ollama = new Ollama({ host: mokksy.baseUrl });
  await mokksy.register({
    method: "POST", path: "/api/chat",
    reply: { kind: "ollama.error", status: 429, message: "Slow down" },
  });

  // the SDK does not export its ResponseError class
  await assert.rejects(ollama.chat({ model: newModel(), messages: userHi, stream: false }), {
    name: "ResponseError", message: "Slow down", status_code: 429,
  });
});
