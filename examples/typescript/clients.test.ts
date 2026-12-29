import assert from "node:assert/strict";
import { after, afterEach, beforeEach, test } from "node:test";
import { MokksyClient, MokksyServer, StreamScript } from "@mokksy/mokksy";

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
await mokksy.stream("/events").replyScript(
  new StreamScript()
    .chunk("hello")
    .error("upstream failed", { delay: 200 })
    .abort({ delay: 50 }),
);
// snips-end: ts_clients_stream

  const response = await fetch(`${mokksy.baseUrl}/events`, { method: "POST" });
  await assert.rejects(response.text());
});

test("feeds a live stream", async () => {
  // [CLIENT-61, CLIENT-63]
// snips-start: ts_clients_live
await mokksy.stream("/live").replyLive();

const response = await fetch(`${mokksy.baseUrl}/live`, { method: "POST" });
const live = await mokksy.awaitLiveStream("/live", 5_000);
await live.chunk("hello");
await live.close();
// snips-end: ts_clients_live

  assert.match(await response.text(), /data: hello/);
});

test("mocks a WebSocket", async () => {
  // [CLIENT-84, CLIENT-85]
  await mokksy.webSocket("/realtime").replyWebSocket();
  await mokksy.webSocketMessage("/realtime").replyMessages(new StreamScript().chunk("pong"));
  const socket = new WebSocket(`${mokksy.baseUrl.replace(/^http/, "ws")}/realtime`);
  const reply = new Promise((resolve, reject) => {
    const fail = (why: string) => () => reject(new Error(why));
    const timer = setTimeout(fail("no reply within 5s"), 5_000);
    socket.onmessage = ({ data }) => { clearTimeout(timer); resolve(data); };
    socket.onclose = () => { clearTimeout(timer); fail("closed before the reply")(); };
  });
  socket.onopen = () => socket.send('"ping"');

  const connection = await mokksy.awaitWebSocket("/realtime", 5_000);

  assert.equal((await connection.awaitMessage()).body(), "ping");
  assert.equal(await reply, "pong");
});

test("connect", async (t) => {
  // [CLIENT-12]
  t.mock.method(MokksyClient, "connect", async () => new MokksyClient(server.baseUrl));
// snips-start: ts_clients_remote
const mokksy = await MokksyClient.connect("http://127.0.0.1:4242");
// snips-end: ts_clients_remote
  assert.equal(mokksy.baseUrl, server.baseUrl);
});
