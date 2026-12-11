import { test } from "node:test";
import assert from "node:assert/strict";
import { GoogleGenAI } from "@google/genai";
import { mokksy } from "./mokksy.ts";

const gemini = new GoogleGenAI({ apiKey: "test-key", httpOptions: { baseUrl: mokksy.baseUrl, apiVersion: "v1beta" } });

test("generateContent", async () => {
  await mokksy.register({
    method: "POST", path: "/v1beta/models/gemini-2.0-flash:generateContent",
    respond: { kind: "gemini.generate", text: "Hello!" },
  });

  const response = await gemini.models.generateContent({ model: "gemini-2.0-flash", contents: "hi" });

  assert.equal(response.text, "Hello!");
});

test("generateContentStream", async () => {
  await mokksy.register({
    method: "POST", path: "/v1beta/models/gemini-2.0-flash:streamGenerateContent",
    respond: { kind: "gemini.generate.stream", chunks: ["1", "2", "3"] },
  });

  let text = "";
  for await (const part of await gemini.models.generateContentStream({ model: "gemini-2.0-flash", contents: "count" })) {
    text += part.text ?? "";
  }

  assert.equal(text, "123");
});
