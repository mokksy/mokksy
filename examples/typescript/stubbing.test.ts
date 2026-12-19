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

test("body", async () => {
  // [SRV-47, SRV-49]
// snips-start: ts_body
await mokksy.register({
  method: "POST",
  path: "/items",
  match: [{ path: "/name", equals: "widget" }, { path: "/quantity", equals: 3 }],
  respond: { kind: "raw", status: 201, body: "accepted" },
});

const response = await fetch(`${mokksy.baseUrl}/items`, {
  method: "POST",
  headers: { "content-type": "application/json" },
  body: JSON.stringify({ name: "widget", quantity: 3 }),
});
assert.equal(response.status, 201);
// snips-end: ts_body
});
