import { test } from "node:test";
import assert from "node:assert/strict";
import { readFileSync, readdirSync } from "node:fs";
import { ModerationStub, OpenAIChatStub, openaiChatWire, ResponsesStub } from "../src/openai.ts";
import type { ChatApi } from "../src/index.ts";
import { AnthropicMessagesStub, anthropicMessagesWire } from "../src/anthropic.ts";
import { A2AStub } from "../src/a2a.ts";
import { OllamaChatStub } from "../src/ollama.ts";
import { GeminiStub } from "../src/gemini.ts";
import { McpStub } from "../src/mcp.ts";
import { RegisteredStub, type StubAdmin, type StubRegistry } from "../src/stub.ts";
import { StreamScript, StreamStub } from "../src/streams.ts";

const fixture = (name: string) =>
  JSON.parse(readFileSync(new URL(`../../../rust/crates/mokksy-client/fixtures/${name}.json`, import.meta.url), "utf8"));

/** Captures what a stub registers instead of sending it. */
function fakeRegistry() {
  const registered: object[] = [];
  const registry: StubRegistry = {
    async register(stub) {
      registered.push(stub);
      return new RegisteredStub({} as StubAdmin, "fake");
    },
  };
  return { registered, registry };
}

const builders: Record<string, (c: StubRegistry) => Promise<unknown>> = {
  "openai-chat-text": (c) => new OpenAIChatStub(c, "/v1/chat/completions", openaiChatWire).model("gpt-6-luna").replyText("Hello"),
  "openai-chat-stream": (c) => new OpenAIChatStub(c, "/v1/chat/completions", openaiChatWire).model("gpt-6-luna").replyStream(["Hel", "lo"]),
  "openai-chat-error-429": (c) => new OpenAIChatStub(c, "/v1/chat/completions", openaiChatWire).model("gpt-6-luna").replyError(429, '{"error":{"message":"rate limited"}}'),
  "anthropic-text": (c) => new AnthropicMessagesStub(c, "/v1/messages", anthropicMessagesWire).model("claude-sonnet-4-5").replyText("Hello"),
  "mcp-tool-text": (c) => new McpStub(c, "/mcp").method("tools/call").toolName("echo").replyToolText("pong"),
  "ollama-chat-stream": (c) => new OllamaChatStub(c, "/api/chat", "ollama.chat").model("llama3.2").replyStream(["Hel", "lo"]),
  "gemini-generate-text": (c) =>
    new GeminiStub(c, "/v1/models/gemini-2.0-flash", "gemini-2.0-flash").replyText("Hello"),
  "a2a-result": (c) =>
    new A2AStub(c, "/a2a").method("SendMessage").replyResult({ message: { role: "ROLE_AGENT", parts: [{ text: "hi" }] } }),
};

for (const [name, build] of Object.entries(builders)) {
  test(`stub payload is the golden fixture ${name}`, async () => {
    // [CLIENT-66]
    const { registered, registry } = fakeRegistry();
    await build(registry);
    assert.deepEqual(registered, [fixture(name)]);
  });
}

// `http-get-raw` is a raw HTTP stub, which the TypeScript client does not offer.
const skipped = new Set(["http-get-raw"]);

const chatBuilders: Record<string, (c: StubRegistry) => ChatApi> = {
  "openai.chat": (c) => new OpenAIChatStub(c, "/v1/chat/completions", openaiChatWire).temperature(0.5).topP(0.9),
  "openai.responses": (c) => new ResponsesStub(c, "/v1/responses").temperature(0.5).topP(0.9),
  "anthropic.messages": (c) => new AnthropicMessagesStub(c, "/v1/messages", anthropicMessagesWire).temperature(0.5).topP(0.9),
  "gemini.generate": (c) => new GeminiStub(c, "/v1/models/m", "m").temperature(0.5).topP(0.9),
  "ollama.chat": (c) => new OllamaChatStub(c, "/api/chat", "ollama.chat").temperature(0.5).topP(0.9),
};

/** The request fields of the matchers: temperature, topP, maxOutputTokens, user message, system message, tool result. */
const matchPaths: Record<string, string[]> = {
  "openai.chat": [
    "/temperature", "/top_p", "/max_completion_tokens", "/messages/[role=user]/content",
    "/messages/[role=system]/content", "/messages/[role=tool]/content",
  ],
  "openai.responses": [
    "/temperature", "/top_p", "/max_output_tokens", "/input",
    "/instructions", "/input/[type=function_call_output]/output",
  ],
  "anthropic.messages": [
    "/temperature", "/top_p", "/max_tokens", "/messages/[role=user]/content",
    "/system", "/messages/*/content/[type=tool_result]/content",
  ],
  "gemini.generate": [
    "/generationConfig/temperature", "/generationConfig/topP", "/generationConfig/maxOutputTokens", "/contents/[role=user]/parts",
    "/systemInstruction", "/contents/*/parts/*/functionResponse/response",
  ],
  "ollama.chat": [
    "/options/temperature", "/options/top_p", "/options/num_predict", "/messages/[role=user]/content",
    "/messages/[role=system]/content", "/messages/[role=tool]/content",
  ],
};

for (const [kind, build] of Object.entries(chatBuilders)) {
  test(`${kind} offers the common chat API`, async () => {
    // [CLIENT-68, CLIENT-24, SRV-85]
    const { registered, registry } = fakeRegistry();
    const chat = () => build(registry).maxOutputTokens(7)
      .userMessageContains("weather").systemMessageContains("brief").toolResultContains("sunny")
      .delayBetweenChunks(5).toolCall("weather", { city: "Tallinn" }, "call-1").toolCall("time");

    await chat().replyToolCalls();
    await chat().replyText("Checking");
    await chat().replyStream(["Checking"]);

    const toolCalls = [{ name: "weather", arguments: { city: "Tallinn" }, id: "call-1" }, { name: "time", arguments: {} }];
    const replies = registered.map((s) => (s as { respond: Record<string, unknown> }).respond);
    assert.deepEqual(replies.map(({ kind, text, chunks }) => ({ kind, text, chunks })), [
      { kind, text: undefined, chunks: undefined },
      { kind, text: "Checking", chunks: undefined },
      { kind: `${kind}.stream`, text: undefined, chunks: ["Checking"] },
    ]);
    for (const reply of replies) assert.deepEqual(reply.toolCalls, toolCalls);
    assert.equal(replies[2].chunkDelayMs, 5);
    const conditions = [{ near: 0.5 }, { near: 0.9 }, { equals: 7 }, { contains: "weather" }, { contains: "brief" }, { contains: "sunny" }];
    for (const { match } of registered as { match: object[] }[]) {
      assert.deepEqual(match.slice(0, 6), conditions.map((c, i) => ({ path: matchPaths[kind][i], ...c })));
    }
  });

  test(`${kind} rejects replyToolCalls without a call`, async () => {
    // [CLIENT-24]
    const { registered, registry } = fakeRegistry();
    await assert.rejects(build(registry).replyToolCalls(), /toolCall/);
    assert.deepEqual(registered, []);
  });
}

test("Gemini rejects replyParts without a part", async () => {
  // [GEMINI-10]
  const { registered, registry } = fakeRegistry();
  await assert.rejects(new GeminiStub(registry, "/v1/models/m", "m").replyParts(), /part/);
  assert.deepEqual(registered, []);
});

test("every fixture has a builder or an explicit skip", () => {
  // [CLIENT-66]
  const dir = new URL("../../../rust/crates/mokksy-client/fixtures/", import.meta.url);
  const names = readdirSync(dir).filter((f) => f.endsWith(".json")).map((f) => f.replace(".json", ""));
  assert.deepEqual(names.sort(), [...Object.keys(builders), ...skipped].sort());
});

test("invalid and zero delays retain their meaning", async () => {
  // [CLIENT-66, SRV-144]
  const { registered, registry } = fakeRegistry();
  const stub = new OpenAIChatStub(registry, "/v1/chat/completions", openaiChatWire);
  assert.throws(() => stub.delay(NaN), RangeError);
  assert.throws(() => stub.delayBetweenChunks(Infinity), RangeError);
  await stub.delay(-1).delayBetweenChunks(-2).replyText("Hello");
  assert.deepEqual((registered[0] as { respond: object }).respond, { kind: "openai.chat", delayMs: -1, chunkDelayMs: -2, text: "Hello" });
});


test("moderation omits the false default", async () => {
  // [CLIENT-66, SRV-144]
  const { registered, registry } = fakeRegistry();
  await new ModerationStub(registry, "/v1/moderations").replyFlagged(false);
  await new ModerationStub(registry, "/v1/moderations").replyFlagged(true);
  assert.deepEqual(registered.map((s) => (s as { respond: object }).respond), [
    { kind: "openai.moderation", categories: [] },
    { kind: "openai.moderation", categories: [], flagged: true },
  ]);
});

test("stream builders register scripted and live payloads", async () => {
  // [CLIENT-60]
  const { registered, registry } = fakeRegistry();
  const script = new StreamScript().chunk("hello").chunk({ n: 1 }, { delay: 12, event: "update" }).error("boom", { delay: 3 }).abort({ delay: 4 });
  await new StreamStub(registry, "/script").framing("ndjson").replyScript(script);
  await new StreamStub(registry, "/live").replyLive();
  assert.deepEqual(registered, [
    { method: "POST", path: "/script", respond: { kind: "stream", framing: "ndjson", steps: [
      { action: "chunk", data: "hello" }, { action: "chunk", data: { n: 1 }, delayMs: 12, event: "update" }, { action: "error", data: "boom", delayMs: 3 }, { action: "abort", delayMs: 4 },
    ] } },
    { method: "POST", path: "/live", respond: { kind: "live" } },
  ]);
});
