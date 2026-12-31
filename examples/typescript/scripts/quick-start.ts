// snips-start: ts_quickstart
import assert from "node:assert/strict";
import { MokksyClient, MokksyServer } from "@mokksy/mokksy";

const server = await MokksyServer.start();
const mokksy = new MokksyClient(server.baseUrl);

await mokksy.register({
  method: "GET",
  path: "/accounts/42",
  respond: { kind: "raw", body: { id: "42", status: "active" } },
});

const response = await fetch(`${mokksy.baseUrl}/accounts/42`);
assert.equal(response.status, 200);
assert.deepEqual(await response.json(), { id: "42", status: "active" });
await server.close();
// snips-end: ts_quickstart
