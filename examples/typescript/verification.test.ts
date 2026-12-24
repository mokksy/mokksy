import assert from "node:assert/strict";
import { afterEach, beforeEach, describe, test } from "node:test";
import { MokksyClient, MokksyServer } from "@mokksy/mokksy";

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
