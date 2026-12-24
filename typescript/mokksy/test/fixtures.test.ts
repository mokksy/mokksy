import { test } from "node:test";
import assert from "node:assert/strict";
import { readFileSync, readdirSync } from "node:fs";
import { ModerationStub, OpenAIChatStub, openaiChatApi } from "../src/openai.ts";
import { AnthropicMessagesStub, anthropicMessagesApi } from "../src/anthropic.ts";
import { A2AStub } from "../src/a2a.ts";
import { OllamaChatStub } from "../src/ollama.ts";
import { GeminiStub } from "../src/gemini.ts";
import { McpStub } from "../src/mcp.ts";
import { RegisteredStub, type StubAdmin, type StubRegistry } from "../src/stub.ts";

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
  "openai-chat-text": (c) => new OpenAIChatStub(c, "/v1/chat/completions", openaiChatApi).model("gpt-6-luna").replyText("Hello"),
  "openai-chat-stream": (c) => new OpenAIChatStub(c, "/v1/chat/completions", openaiChatApi).model("gpt-6-luna").replyStream(["Hel", "lo"]),
  "openai-chat-error-429": (c) => new OpenAIChatStub(c, "/v1/chat/completions", openaiChatApi).model("gpt-6-luna").replyError(429, '{"error":{"message":"rate limited"}}'),
  "anthropic-text": (c) => new AnthropicMessagesStub(c, "/v1/messages", anthropicMessagesApi).model("claude-sonnet-4-5").replyText("Hello"),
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

test("Ollama tool calls preserve an optional ID", async () => {
  // [CLIENT-24, SRV-85]
  const { registered, registry } = fakeRegistry();
  await new OllamaChatStub(registry, "/api/chat", "ollama.chat").toolCall("weather", { city: "Tallinn" }, "call-1").replyToolCalls();
  assert.deepEqual((registered[0] as { respond: { toolCalls: unknown } }).respond.toolCalls,
    [{ name: "weather", arguments: { city: "Tallinn" }, id: "call-1" }]);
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
  const stub = new OpenAIChatStub(registry, "/v1/chat/completions", openaiChatApi);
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
