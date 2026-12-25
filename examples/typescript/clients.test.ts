import assert from "node:assert/strict";
import { after, afterEach, beforeEach, test } from "node:test";
import { MokksyClient, MokksyServer } from "@mokksy/mokksy";

const server = await MokksyServer.start();
const sharedMokksy = new MokksyClient(server.baseUrl);
after(() => server.close());

// snips-start: ts_clients_scope
let mokksy: MokksyClient;

beforeEach(() => {
  mokksy = sharedMokksy.scope();
});

afterEach(async () => {
  try {
    await mokksy.verifyNoUnexpectedRequests();
  } finally {
    await mokksy.reset();
  }
});
// snips-end: ts_clients_scope

test("replies with an error", async () => {
  // [CLIENT-22]
// snips-start: ts_clients_errors
const error = { message: "Rate limit reached", type: "rate_limit_error" };
await mokksy.openaiChat().userMessageContains("boom").replyError(429, JSON.stringify({ error }));
// snips-end: ts_clients_errors

  const response = await fetch(`${mokksy.baseUrl}/v1/chat/completions`, {
    method: "POST",
    headers: { "content-type": "application/json" },
    body: JSON.stringify({ model: "gpt-6-luna", messages: [{ role: "user", content: "boom" }] }),
  });
  assert.equal(response.status, 429);
  assert.deepEqual(await response.json(), { error });
});

test("registers stub JSON", async () => {
  // [CLIENT-22]
// snips-start: ts_clients_raw
await mokksy.register({ method: "GET", path: "/ping", respond: { kind: "raw", body: "pong" } });
// snips-end: ts_clients_raw

  assert.equal(await (await fetch(`${mokksy.baseUrl}/ping`)).text(), "pong");
});

test("scripts a stream", async () => {
  // [CLIENT-60]
// snips-start: ts_clients_stream
await mokksy.register({
  method: "POST",
  path: "/events",
  respond: {
    kind: "stream",
    steps: [
      { action: "chunk", data: "hello" },
      { action: "error", data: "upstream failed", delayMs: 200 },
      { action: "abort", delayMs: 50 },
    ],
  },
});
// snips-end: ts_clients_stream

  const response = await fetch(`${mokksy.baseUrl}/events`, { method: "POST" });
  await assert.rejects(response.text());
});

test("feeds a live stream", async () => {
  // [CLIENT-60]
// snips-start: ts_clients_live
await mokksy.register({ method: "POST", path: "/live", respond: { kind: "live" } });

const response = await fetch(`${mokksy.baseUrl}/live`, { method: "POST" });
const id = encodeURIComponent(response.headers.get("x-mokksy-stream-id") ?? "");
const send = (command: object) =>
  fetch(`${server.baseUrl}/__mokksy/streams/${id}/commands`, {
    method: "POST",
    headers: { "content-type": "application/json" },
    body: JSON.stringify(command),
  });
await send({ action: "chunk", data: "hello" });
await send({ action: "close" });
// snips-end: ts_clients_live

  assert.match(await response.text(), /data: hello/);
});

test("connect", async (t) => {
  // [CLIENT-12]
  t.mock.method(MokksyClient, "connect", async () => new MokksyClient(server.baseUrl));
// snips-start: ts_clients_remote
const mokksy = await MokksyClient.connect("http://127.0.0.1:4242");
// snips-end: ts_clients_remote
  assert.equal(mokksy.baseUrl, server.baseUrl);
});
