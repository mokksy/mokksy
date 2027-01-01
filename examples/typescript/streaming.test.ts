import assert from "node:assert/strict";
import { afterEach, beforeEach, test } from "node:test";
import { Mokksy, MokksyServer, SseScript, StreamScript, type MokksyScope } from "@mokksy/mokksy";

const server = await MokksyServer.start();
const root = new Mokksy(server.baseUrl);
let mokksy: MokksyScope;

beforeEach(() => {
  mokksy = root.scope();
});
afterEach(() => mokksy.reset());
test.after(() => server.close());

test("live", async () => {
  // [CLIENT-61, CLIENT-63]
// snips-start: ts_live
const events = await mokksy.sse("/sse-ll").replyLive();

const response = await fetch(`${mokksy.baseUrl}/sse-ll`, { method: "POST" });
const live = await events.awaitConnection(5_000);
await live.send("heartbeat");
await live.close();

assert.match(await response.text(), /data: heartbeat/);
// snips-end: ts_live
});

test("raw", async () => {
  // [SRV-76]
// snips-start: ts_raw
await mokksy.stream("/download").framing("raw").replyScript(
  new StreamScript().send("part-1\n").send("part-2\n", { delayMs: 50 }),
);

const response = await fetch(`${mokksy.baseUrl}/download`, { method: "POST" });
assert.equal(await response.text(), "part-1\npart-2\n");
// snips-end: ts_raw
});

test("sse", async () => {
  // [SRV-75, SRV-76]
// snips-start: ts_sse
await mokksy.sse("/sse").replyScript(
  new SseScript().send("One", { delayMs: 200 }).send("Two", { delayMs: 50 }),
);

const response = await fetch(`${mokksy.baseUrl}/sse`, { method: "POST" });
assert.equal(response.status, 200);
assert.match(response.headers.get("content-type") ?? "", /^text\/event-stream/);
assert.match(await response.text(), /data: One\r?\n\r?\ndata: Two/);
// snips-end: ts_sse
});
