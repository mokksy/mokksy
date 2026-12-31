// snips-start: ts_quickstart
import assert from "node:assert/strict";
import { Mokksy } from "@mokksy/mokksy";

const mokksy = await Mokksy.start();

await mokksy.register({
  method: "GET",
  path: "/accounts/42",
  reply: { kind: "raw", body: { id: "42", status: "active" } },
});

const response = await fetch(`${mokksy.baseUrl}/accounts/42`);
assert.equal(response.status, 200);
assert.deepEqual(await response.json(), { id: "42", status: "active" });
await mokksy.close();
// snips-end: ts_quickstart
