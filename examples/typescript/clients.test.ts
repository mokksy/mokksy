import assert from "node:assert/strict";
import { after, afterEach, beforeEach, test } from "node:test";
import { Mokksy, MokksyServer, SseScript, StreamScript, type MokksyScope } from "@mokksy/mokksy";

const server = await MokksyServer.start();
const sharedMokksy = new Mokksy(server.baseUrl);
after(() => server.close());

// snips-start: ts_clients_scope
let mokksy: MokksyScope;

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
await mokksy.openai.chat().userMessageContains("boom")
  .replyError(429, { message: "Rate limit reached", retryAfterMs: 1_000 });
// snips-end: ts_clients_errors

  const response = await fetch(`${mokksy.baseUrl}/v1/chat/completions`, {
    method: "POST",
    headers: { "content-type": "application/json" },
    body: JSON.stringify({ model: "gpt-6-luna", messages: [{ role: "user", content: "boom" }] }),
  });
  assert.equal(response.status, 429);
  assert.equal(response.headers.get("retry-after"), "1");
  assert.deepEqual(await response.json(),
    { error: { message: "Rate limit reached", type: "rate_limit_error", param: null, code: null } });
});

test("registers stub JSON", async () => {
  // [CLIENT-22]
// snips-start: ts_clients_raw
await mokksy.register({ method: "GET", path: "/ping", reply: { kind: "raw", body: "pong" } });
// snips-end: ts_clients_raw

  assert.equal(await (await fetch(`${mokksy.baseUrl}/ping`)).text(), "pong");
});

test("scripts a stream", async () => {
  // [CLIENT-60]
// snips-start: ts_clients_stream
await mokksy.sse("/events").replyScript(
  new SseScript()
    .send("hello")
    .error("upstream failed", { delayMs: 200 })
    .abort({ delayMs: 50 }),
);
// snips-end: ts_clients_stream

  const response = await fetch(`${mokksy.baseUrl}/events`, { method: "POST" });
  await assert.rejects(response.text());
});

test("feeds a live stream", async () => {
  // [CLIENT-61, CLIENT-63]
// snips-start: ts_clients_live
const events = await mokksy.sse("/live").replyLive();

const response = await fetch(`${mokksy.baseUrl}/live`, { method: "POST" });
const live = await events.awaitConnection(5_000);
await live.send("hello");
await live.close();
// snips-end: ts_clients_live

  assert.match(await response.text(), /data: hello/);
});

test("mocks a WebSocket", async () => {
  // [CLIENT-84, CLIENT-85]
  const realtime = await mokksy.webSocket("/realtime").onOpen().reply(new StreamScript());
  await mokksy.webSocket("/realtime").onMessage().reply(new StreamScript().send("pong"));
  const socket = new WebSocket(`${mokksy.baseUrl.replace(/^http/, "ws")}/realtime`);
  const reply = new Promise((resolve, reject) => {
    const fail = (why: string) => () => reject(new Error(why));
    const timer = setTimeout(fail("no reply within 5s"), 5_000);
    socket.onmessage = ({ data }) => { clearTimeout(timer); resolve(data); };
    socket.onclose = () => { clearTimeout(timer); fail("closed before the reply")(); };
  });
  socket.onopen = () => socket.send('"ping"');

  const connection = await realtime.awaitConnection(5_000);

  assert.equal((await connection.awaitMessage()).body(), "ping");
  assert.equal(await reply, "pong");
});

test("connect", async (t) => {
  // [CLIENT-12]
  t.mock.method(Mokksy, "connect", async () => new Mokksy(server.baseUrl));
// snips-start: ts_clients_remote
const mokksy = await Mokksy.connect("http://127.0.0.1:4242");
// snips-end: ts_clients_remote
  assert.equal(mokksy.baseUrl, server.baseUrl);
});
