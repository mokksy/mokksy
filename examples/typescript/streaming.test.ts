import assert from "node:assert/strict";
import { afterEach, beforeEach, test } from "node:test";
import { MokksyClient, MokksyServer } from "@mokksy/mokksy";

const server = await MokksyServer.start();
const root = new MokksyClient(server.baseUrl);
let mokksy: MokksyClient;

beforeEach(() => {
  mokksy = root.scope();
});
afterEach(() => mokksy.reset());
test.after(() => server.close());

test("live", async () => {
  // [CLIENT-61, CLIENT-63]
// snips-start: ts_live
await mokksy.register({ method: "POST", path: "/sse-ll", respond: { kind: "live" } });

// the stream stays open until the test closes it
const response = await fetch(`${mokksy.baseUrl}/sse-ll`, { method: "POST" });
const id = encodeURIComponent(response.headers.get("x-mokksy-stream-id") ?? "");
const send = (command: object) =>
  fetch(`${server.baseUrl}/__mokksy/streams/${id}/commands`, {
    method: "POST",
    headers: { "content-type": "application/json" },
    body: JSON.stringify(command),
  });
await send({ action: "chunk", data: "heartbeat" });
await send({ action: "close" });

assert.match(await response.text(), /data: heartbeat/);
// snips-end: ts_live
});

test("raw", async () => {
  // [SRV-76]
// snips-start: ts_raw
await mokksy.register({
  method: "POST",
  path: "/download",
  respond: {
    kind: "stream", framing: "raw",
    steps: [{ action: "chunk", data: "part-1\n" }, { action: "chunk", data: "part-2\n", delayMs: 50 }],
  },
});

const response = await fetch(`${mokksy.baseUrl}/download`, { method: "POST" });
assert.equal(await response.text(), "part-1\npart-2\n");
// snips-end: ts_raw
});

test("sse", async () => {
  // [SRV-75, SRV-76]
// snips-start: ts_sse
await mokksy.register({
  method: "POST",
  path: "/sse",
  respond: {
    kind: "stream", framing: "sse",
    steps: [{ action: "chunk", data: "One", delayMs: 200 }, { action: "chunk", data: "Two", delayMs: 50 }],
  },
});

const response = await fetch(`${mokksy.baseUrl}/sse`, { method: "POST" });
assert.equal(response.status, 200);
assert.match(response.headers.get("content-type") ?? "", /^text\/event-stream/);
assert.match(await response.text(), /data: One\r?\n\r?\ndata: Two/);
// snips-end: ts_sse
});
