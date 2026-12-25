import assert from "node:assert/strict";
import { after, test } from "node:test";
import { MokksyClient, MokksyServer } from "@mokksy/mokksy";

const server = await MokksyServer.start();
const mokksy = new MokksyClient(server.baseUrl);
after(() => server.close());

test("delays", async () => {
  // [SRV-70, SRV-75]
// snips-start: ts_delay
await mokksy.register({
  method: "GET",
  path: "/slow",
  respond: { kind: "raw", delayMs: 2_000, body: "eventually-ok" },
});
// snips-end: ts_delay
  await assert.rejects(fetch(`${mokksy.baseUrl}/slow`, { signal: AbortSignal.timeout(200) }));

// snips-start: ts_chunks
await mokksy.register({
  method: "GET",
  path: "/slow-stream",
  respond: {
    kind: "stream", framing: "raw",
    steps: [{ action: "chunk", data: "first\n" }, { action: "chunk", data: "second\n", delayMs: 500 }],
  },
});
// snips-end: ts_chunks
  assert.equal(await (await fetch(`${mokksy.baseUrl}/slow-stream`)).text(), "first\nsecond\n");
});

test("hang", async () => {
  // [SRV-76]
// snips-start: ts_hang
await mokksy.register({
  method: "GET",
  path: "/never-finishes",
  respond: { kind: "live", framing: "sse" },
});
// snips-end: ts_hang
  const response = await fetch(`${mokksy.baseUrl}/never-finishes`, { signal: AbortSignal.timeout(500) });
  await assert.rejects(response.text());
});

test("rate limit", async () => {
  // [SRV-72, SRV-73]
// snips-start: ts_rate_limit
await mokksy.register({
  method: "POST",
  path: "/payments",
  respond: {
    kind: "raw", status: 429,
    headers: { "Retry-After": "30" },
    body: { error: "rate_limited" },
  },
});
// snips-end: ts_rate_limit
  const response = await fetch(`${mokksy.baseUrl}/payments`, { method: "POST" });
  assert.equal(response.status, 429);
  assert.equal(response.headers.get("retry-after"), "30");
});

test("malformed SSE", async () => {
  // [SRV-145]
// snips-start: ts_malformed
await mokksy.register({
  method: "GET",
  path: "/malformed-sse",
  respond: {
    kind: "stream", framing: "raw",
    headers: { "Content-Type": "text/event-stream" },
    steps: [{ action: "chunk", data: "data: {invalid json}\n\n" }],
  },
});
// snips-end: ts_malformed
  assert.equal(await (await fetch(`${mokksy.baseUrl}/malformed-sse`)).text(), "data: {invalid json}\n\n");
});

test("wrong data", async () => {
  // [SRV-145, CLIENT-23]
// snips-start: ts_wrong_data
const model = "gpt-6-luna";
await mokksy.openaiChat().model(model).replyError(200, JSON.stringify({
  id: "c", object: "chat.completion", created: 0, model,
  choices: [{ index: 0, finish_reason: "tool_calls", message: { role: "assistant", content: null,
    tool_calls: [{ id: "call-1", type: "function", function: { name: "get_weather", arguments: '{"city":' } }] } }],
}));
// snips-end: ts_wrong_data
  const response = await fetch(`${mokksy.baseUrl}/v1/chat/completions`, {
    method: "POST",
    headers: { "content-type": "application/json" },
    body: JSON.stringify({ model, messages: [] }),
  });
  const completion = (await response.json()) as any;
  assert.equal(completion.choices[0].message.tool_calls[0].function.arguments, '{"city":');
});

test("partial failure", async () => {
  // [SRV-75]
// snips-start: ts_partial
await mokksy.register({
  method: "GET",
  path: "/partial-stream",
  respond: {
    kind: "stream", framing: "raw",
    steps: [{ action: "chunk", data: "first\n" }, { action: "abort", delayMs: 50 }],
  },
});
// snips-end: ts_partial
  await assert.rejects(async () => (await fetch(`${mokksy.baseUrl}/partial-stream`)).text());
});
