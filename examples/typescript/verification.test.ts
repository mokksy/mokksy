import assert from "node:assert/strict";
import { afterEach, beforeEach, describe, test } from "node:test";
import { EventQuery, MokksyClient, MokksyServer } from "@mokksy/mokksy";

const server = await MokksyServer.start();
const root = new MokksyClient(server.baseUrl);
let mokksy: MokksyClient;

beforeEach(() => {
  mokksy = root.scope();
});
afterEach(() => mokksy.reset());
test.after(() => server.close());

describe("verification lifecycle", () => {
// snips-start: ts_lifecycle
const sharedMokksy = new MokksyClient(server.baseUrl);
let scoped: MokksyClient;

beforeEach(() => {
  scoped = sharedMokksy.scope();
});

afterEach(async () => {
  try {
    await scoped.verifyNoUnexpectedRequests();
    await scoped.verifyNoUnmatchedStubs();
  } finally {
    await scoped.reset();
  }
});
// snips-end: ts_lifecycle

  test("verifies matched requests after test", async () => {
    // [CLIENT-40, CLIENT-41]
    await scoped.register({
      method: "GET",
      path: "/ping",
      respond: { kind: "raw", body: "pong" },
    });
    assert.equal(await (await fetch(`${scoped.baseUrl}/ping`)).text(), "pong");
  });
});

test("inspect", async () => {
  // [CLIENT-31]
// snips-start: ts_inspect
const stub = await mokksy.register({
  method: "GET",
  path: "/accounts/42",
  respond: { kind: "raw", body: "found" },
});

await fetch(`${mokksy.baseUrl}/accounts/42`);
await fetch(`${mokksy.baseUrl}/unknown`);

assert.equal(await stub.matchCount(), 1);
assert.equal((await stub.requests()).length, 1);          // requests this stub served
assert.equal((await mokksy.unmatchedRequests()).length, 1); // requests that matched no stub
// snips-end: ts_inspect
});

test("reset", async () => {
  // [SRV-94]
// snips-start: ts_reset
// Clears the stubs and the journal of this client's scope
await mokksy.reset();
// snips-end: ts_reset
});

test("verify", async () => {
  // [CLIENT-40, CLIENT-41]
// snips-start: ts_unmatched_stubs
await mokksy.verifyNoUnmatchedStubs();
// snips-end: ts_unmatched_stubs

// snips-start: ts_unexpected_requests
await mokksy.verifyNoUnexpectedRequests();
// snips-end: ts_unexpected_requests
});

test("events", async () => {
  // [CLIENT-80, CLIENT-81]
await mokksy.register({ method: "POST", path: "/authorize", respond: { kind: "raw", body: "ok" } });
await mokksy.register({ method: "POST", path: "/capture", respond: { kind: "raw", body: "ok" } });
await fetch(`${mokksy.baseUrl}/authorize`, { method: "POST" });
await fetch(`${mokksy.baseUrl}/capture`, { method: "POST" });
// snips-start: ts_events
// Waits up to 5 seconds for the request
const captured = await mokksy.awaitEvent(EventQuery.request("/capture"));
assert.equal(captured.request.method, "POST");

await mokksy.verifyOrder(EventQuery.request("/authorize"), EventQuery.request("/capture"));
await mokksy.verifyNoEvents(EventQuery.request("/refund"), 100);
// snips-end: ts_events
});
