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

test("specificity", async () => {
  // [SRV-46, SRV-60]
// snips-start: ts_specificity
// Generic: matches any POST to /users
await mokksy.register({ method: "POST", path: "/users", respond: { kind: "raw", body: "any user" } });

// Specific: matches only requests whose body contains "admin"
await mokksy.register({
  method: "POST", path: "/users", bodyContains: ["admin"],
  respond: { kind: "raw", body: "admin user" },
});

const post = async (body: string) =>
  (await fetch(`${mokksy.baseUrl}/users`, { method: "POST", body })).text();
assert.match(await post("admin"), /admin user/);
assert.match(await post("regular"), /any user/);
// snips-end: ts_specificity
});

test("priority", async () => {
  // [SRV-60]
// snips-start: ts_priority
// Fallback: any "gpt" model, with a lower priority
await mokksy.register({
  method: "POST", path: "/v1/chat/completions", priority: -1,
  match: [{ path: "/model", contains: "gpt" }],
  respond: { kind: "raw", status: 400, body: { error: "unsupported model" } },
});

// Specific: the default priority is 0
await mokksy.register({
  method: "POST", path: "/v1/chat/completions",
  match: [{ path: "/model", equals: "gpt-6.2-sol" }],
  respond: { kind: "raw", body: "gpt-6.2-sol reply" },
});

const chat = async (model: string) =>
  (await fetch(`${mokksy.baseUrl}/v1/chat/completions`, { method: "POST", body: JSON.stringify({ model }) })).status;
assert.equal(await chat("gpt-6.2-sol"), 200);
assert.equal(await chat("gpt-6-luna"), 400);
// snips-end: ts_priority
});
