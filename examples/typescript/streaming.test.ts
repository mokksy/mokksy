import assert from "node:assert/strict";
import { afterEach, beforeEach, test } from "node:test";
import { MokksyClient, MokksyServer, StreamScript } from "@mokksy/mokksy";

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
await mokksy.stream("/sse-ll").replyLive();

const response = await fetch(`${mokksy.baseUrl}/sse-ll`, { method: "POST" });
const live = await mokksy.awaitLiveStream("/sse-ll", 5_000);
await live.chunk("heartbeat");
await live.close();

assert.match(await response.text(), /data: heartbeat/);
// snips-end: ts_live
});

test("raw", async () => {
  // [SRV-76]
// snips-start: ts_raw
await mokksy.stream("/download").framing("raw").replyScript(
  new StreamScript().chunk("part-1\n").chunk("part-2\n", { delay: 50 }),
);

const response = await fetch(`${mokksy.baseUrl}/download`, { method: "POST" });
assert.equal(await response.text(), "part-1\npart-2\n");
// snips-end: ts_raw
});

test("sse", async () => {
  // [SRV-75, SRV-76]
// snips-start: ts_sse
await mokksy.stream("/sse").replyScript(
  new StreamScript().chunk("One", { delay: 200 }).chunk("Two", { delay: 50 }),
);

const response = await fetch(`${mokksy.baseUrl}/sse`, { method: "POST" });
assert.equal(response.status, 200);
assert.match(response.headers.get("content-type") ?? "", /^text\/event-stream/);
assert.match(await response.text(), /data: One\r?\n\r?\ndata: Two/);
// snips-end: ts_sse
});
