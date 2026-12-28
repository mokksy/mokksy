import assert from "node:assert/strict";
import { afterEach, beforeEach, test } from "node:test";
import { EventQuery, MokksyClient, MokksyServer } from "@mokksy/mokksy";

const server = await MokksyServer.start();
const root = new MokksyClient(server.baseUrl);
let mokksy: MokksyClient;

beforeEach(() => {
  mokksy = root.scope();
});
afterEach(() => mokksy.reset());
test.after(() => server.close());

/** Stands in for the code under test, which notifies a subscriber. */
function shipOrder(webhookUrl: string): Promise<Response> {
  return fetch(webhookUrl, {
    method: "POST",
    headers: { "content-type": "application/json", "x-signature": "sha256=abc" },
    body: JSON.stringify({ event: "order.shipped", orderId: "42" }),
  });
}

/** Stands in for the code under test, which retries once. */
async function shipOrderWithRetry(webhookUrl: string): Promise<void> {
  if (!(await shipOrder(webhookUrl)).ok) await shipOrder(webhookUrl);
}

test("receive", async () => {
  // [CLIENT-80]
// snips-start: ts_receive
await mokksy.register({ method: "POST", path: "/hooks/orders", respond: { kind: "raw", status: 204 } });

await shipOrder(`${mokksy.baseUrl}/hooks/orders`); // your code

const webhook = await mokksy.awaitEvent(
  EventQuery.request("/hooks/orders").matchEquals("/event", "order.shipped"),
);
assert.equal(webhook.request.headers["x-signature"], "sha256=abc");
// snips-end: ts_receive
});

test("retry", async () => {
  // [CLIENT-80, CLIENT-81, SRV-61]
// snips-start: ts_retry
const hook = { method: "POST", path: "/hooks/orders" };
await mokksy.register({ ...hook, once: true, respond: { kind: "raw", status: 503 } });
const accepted = await mokksy.register({ ...hook, respond: { kind: "raw", status: 204 } });

await shipOrderWithRetry(`${mokksy.baseUrl}/hooks/orders`); // your code

await accepted.awaitRequests(1);
await mokksy.verifyEvents(EventQuery.request("/hooks/orders"), { times: 2 });
// snips-end: ts_retry
});

test("send", async () => {
  // [SRV-163, SRV-164, SRV-169]
await mokksy.register({ method: "POST", path: "/app/payment-hook", respond: { kind: "raw", status: 204 } });
const appUrl = `${mokksy.baseUrl}/app`;
// snips-start: ts_send
await mokksy.register({
  method: "POST",
  path: "/payments",
  respond: { kind: "raw", status: 202, body: { id: "pay_1", status: "pending" } },
  then: [{
    action: "webhook",
    url: `${appUrl}/payment-hook`, // an endpoint of your application
    headers: { "x-signature": "sha256=abc" },
    data: { id: "pay_1", status: "paid" },
    delayMs: 200,
  }],
});

await fetch(`${mokksy.baseUrl}/payments`, { method: "POST" }); // your code calls the provider

// Your application has answered the webhook; now check what it did
await mokksy.awaitEvent(EventQuery.any().where((event) => event.type === "webhookReply"));
// snips-end: ts_send
const received = await mokksy.awaitEvent(EventQuery.request("/app/payment-hook"));
assert.deepEqual(received.request.body(), { id: "pay_1", status: "paid" });
});
