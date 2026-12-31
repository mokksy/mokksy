// snips-start: ts_first_integration
import assert from "node:assert/strict";
import { MokksyClient, MokksyServer } from "@mokksy/mokksy";

function riskClient(baseUrl: string) {
  return {
    check(customerId: number, amount: number) {
      return fetch(`${baseUrl}/risk/check`, {
        method: "POST",
        headers: { "content-type": "application/json" },
        body: JSON.stringify({ customerId, amount }),
      });
    },
  };
}

const server = await MokksyServer.start();
const mokksy = new MokksyClient(server.baseUrl);

const stub = await mokksy.register({
  method: "POST",
  path: "/risk/check",
  match: [
    { path: "/customerId", equals: 123 },
    { path: "/amount", equals: 2500 },
  ],
  respond: { kind: "raw", status: 202, body: { decision: "review" } },
});

const response = await riskClient(mokksy.baseUrl).check(123, 2500);

assert.equal(response.status, 202);
assert.deepEqual(await response.json(), { decision: "review" });
await mokksy.verifyNoUnexpectedRequests();
assert.equal((await stub.requests()).length, 1);
await server.close();
// snips-end: ts_first_integration
