import { test } from "node:test";
import assert from "node:assert/strict";
import { Ollama } from "ollama";
import { mokksy } from "./mokksy.ts";

const ollama = new Ollama({ host: mokksy.baseUrl });

test("chat [SRV-86]", async () => {
  await mokksy.register({
    method: "POST", path: "/api/chat", match: [{ path: "/stream", equals: false }],
    respond: { kind: "ollama.chat", text: "Hello!" },
  });

  const response = await ollama.chat({ model: "llama3", messages: [{ role: "user", content: "hi" }], stream: false });

  assert.equal(response.message.content, "Hello!");
});

test("streaming chat [SRV-86]", async () => {
  await mokksy.register({
    method: "POST", path: "/api/chat", match: [{ path: "/stream", equals: true }],
    respond: { kind: "ollama.chat.stream", chunks: ["1", "2", "3"] },
  });

  let text = "";
  const stream = await ollama.chat({ model: "llama3", messages: [{ role: "user", content: "count" }], stream: true });
  for await (const part of stream) text += part.message.content;

  assert.equal(text, "123");
});
