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

test("get", async () => {
  // [SRV-73]
// snips-start: ts_get
await mokksy.register({
  method: "GET",
  path: "/ping",
  headers: { Foo: "bar" },
  respond: { kind: "raw", body: { response: "Pong" } },
});

const response = await fetch(`${mokksy.baseUrl}/ping`, {
  headers: { Foo: "bar" },
});
assert.equal(response.status, 200);
assert.deepEqual(await response.json(), { response: "Pong" });
// snips-end: ts_get

// snips-start: ts_get_unmatched
const notFound = await fetch(`${mokksy.baseUrl}/ping`, {
  headers: { Foo: "baz" },
});
assert.equal(notFound.status, 404);
// snips-end: ts_get_unmatched
});

test("post", async () => {
  // [SRV-72, SRV-73]
// snips-start: ts_post
await mokksy.register({
  method: "POST",
  path: "/things",
  match: [{ path: "/id", equals: "42" }],
  respond: {
    kind: "raw", status: 201, body: { id: "42", name: "thing-42" },
    headers: { Location: "/things/42" },
  },
});

const response = await fetch(`${mokksy.baseUrl}/things`, {
  method: "POST",
  headers: { "content-type": "application/json" },
  body: JSON.stringify({ id: "42" }),
});
assert.equal(response.status, 201);
assert.equal(response.headers.get("location"), "/things/42");
assert.deepEqual(await response.json(), { id: "42", name: "thing-42" });
// snips-end: ts_post
});

test("status only", async () => {
  // [SRV-73]
// snips-start: ts_status
await mokksy.register({
  method: "DELETE",
  path: "/accounts/42",
  respond: { kind: "raw", status: 204 },
});
// snips-end: ts_status
  assert.equal((await fetch(`${mokksy.baseUrl}/accounts/42`, { method: "DELETE" })).status, 204);
});

test("once", async () => {
  // [SRV-60]
// snips-start: ts_once
await mokksy.register({
  method: "GET",
  path: "/token",
  once: true,
  respond: { kind: "raw", body: { token: "test-token" } },
});
// snips-end: ts_once
  assert.equal((await fetch(`${mokksy.baseUrl}/token`)).status, 200);
  assert.equal((await fetch(`${mokksy.baseUrl}/token`)).status, 404);
});
