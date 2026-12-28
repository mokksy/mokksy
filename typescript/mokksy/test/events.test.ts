import { after, before, test } from "node:test";
import assert from "node:assert/strict";
import { AssertionError } from "node:assert";
import { createServer } from "node:http";
import { once } from "node:events";
import type { AddressInfo } from "node:net";
import { setTimeout as delay } from "node:timers/promises";
import { EventQuery, MokksyClient, MokksyServer } from "../src/index.ts";

let server: MokksyServer;

before(async () => { server = await MokksyServer.start(); });
after(() => server.close());

type Post = (path: string, body: object) => Promise<void>;

async function scoped(block: (mokksy: MokksyClient, post: Post, pay: string, ship: string) => Promise<void>) {
  const mokksy = new MokksyClient(server.baseUrl).scope();
  const post: Post = async (path, body) => {
    await (await fetch(mokksy.baseUrl + path, { method: "POST", body: JSON.stringify(body) })).arrayBuffer();
  };
  try {
    await block(mokksy, post, `/pay-${crypto.randomUUID()}`, `/ship-${crypto.randomUUID()}`);
  } finally {
    await mokksy.reset();
  }
}

test("events are filtered by path, stub, matchers, position and predicate", () => scoped(async (mokksy, post, pay, ship) => {
  // [CLIENT-80]
  const stub = await mokksy.register({ path: pay, respond: { kind: "raw" } });
  await post(pay, { amount: 10, note: "first order" });
  await post(pay, { amount: 20 });
  await post(ship, {});

  const all = await mokksy.events(EventQuery.any());
  assert.deepEqual(all.map((e) => e.request.path), [pay, pay, ship]);
  assert.deepEqual(all.map((e) => e.type), ["request", "request", "request"]);
  const seqs = async (query: EventQuery) => (await mokksy.events(query)).map((e) => e.seq);
  assert.deepEqual(await seqs(EventQuery.request(pay).matchEquals("/amount", 20)), [all[1].seq]);
  assert.deepEqual(await seqs(EventQuery.any().matchContains("/note", "first")), [all[0].seq]);
  assert.deepEqual(await seqs(EventQuery.any().matchNear("/amount", 10)), [all[0].seq]);
  assert.deepEqual(await seqs(EventQuery.any().stub(stub)), [all[0].seq, all[1].seq]);
  assert.deepEqual(await seqs(EventQuery.any().after(all[1])), [all[2].seq]);
  assert.deepEqual(await seqs(EventQuery.any().where((e) => e.request.body("/amount") === 20)), [all[1].seq]);
}));

test("awaitEvent and awaitEvents wait for later arrivals and list what came on timeout", () =>
  scoped(async (mokksy, post, pay, ship) => {
    // [CLIENT-80]
    await post(pay, { n: 1 });
    const later = delay(100).then(() => post(pay, { n: 2 }));
    const both = await mokksy.awaitEvents(EventQuery.request(pay), 2);
    assert.deepEqual(both.map((e) => e.request.body("/n")), [1, 2]);
    await later;
    assert.equal((await mokksy.awaitEvent(EventQuery.request(pay))).seq, both[0].seq);

    await assert.rejects(mokksy.awaitEvent(EventQuery.request(ship), 100),
      (e: Error) => e instanceof AssertionError && e.message.includes(`No event request ${ship}`) && e.message.includes(`POST ${pay}`));
    await assert.rejects(mokksy.awaitEvents(EventQuery.request(pay), 3, 100), /Found 2 of 3 events/);
    await assert.rejects(mokksy.awaitEvents(EventQuery.request(pay), 0), RangeError);
    await assert.rejects(mokksy.awaitEvent(EventQuery.request(pay), -1), RangeError);
  }));

test("counts, absence and order are verified", () => scoped(async (mokksy, post, pay, ship) => {
  // [CLIENT-81]
  await post(pay, { n: 1 });
  await post(ship, {});

  await mokksy.verifyEvents(EventQuery.request(pay), { times: 1 });
  await assert.rejects(mokksy.verifyEvents(EventQuery.request(pay), { times: 2 }), /expected 2, found 1/);
  await mokksy.verifyNoEvents(EventQuery.request(pay).where(() => false), 100);
  await assert.rejects(mokksy.verifyNoEvents(EventQuery.request(pay), 100), AssertionError);
  await mokksy.verifyOrder(EventQuery.request(pay), EventQuery.request(ship));
  await assert.rejects(mokksy.verifyOrder(EventQuery.request(ship), EventQuery.request(pay)), AssertionError);
}));

test("awaitRequests waits for the stub to serve", () => scoped(async (mokksy, post, pay) => {
  // [CLIENT-82]
  const stub = await mokksy.register({ path: pay, respond: { kind: "raw" } });
  const later = delay(100).then(() => post(pay, {}));
  await stub.awaitRequests(1);
  await later;
  await assert.rejects(stub.awaitRequests(2, 100), /served 1 request\(s\), expected 2/);
}));

/** A server whose event queries report a drop and find the event on the third, or never answer. */
async function fakeServer(stall: boolean, block: (mokksy: MokksyClient) => Promise<void>) {
  let queries = 0;
  const fake = createServer((request, response) => {
    if (request.url === "/__mokksy/stubs") return void response.writeHead(201).end(JSON.stringify({ id: "s" }));
    if (request.url?.startsWith("/__mokksy/requests")) return void response.writeHead(200, { "x-mokksy-count": "0" }).end("[]");
    if (stall) return;
    const found = ++queries === 3
      ? [{ seq: 9, type: "request", method: "POST", path: "/late", headers: {}, receivedAtMs: 1, body: null }]
      : [];
    request.resume();
    response.writeHead(200, { "mokksy-journal-last-seq": "8", "mokksy-journal-dropped-through": "4" });
    response.end(JSON.stringify(found));
  });
  fake.listen(0, "127.0.0.1");
  await once(fake, "listening");
  try {
    await block(new MokksyClient(`http://127.0.0.1:${(fake.address() as AddressInfo).port}`));
  } finally {
    fake.closeAllConnections();
    fake.close();
  }
}

test("dropped events fail counts but not waiting", () => fakeServer(false, async (mokksy) => {
  // [CLIENT-80, CLIENT-81]
  assert.equal((await mokksy.awaitEvent(EventQuery.any())).seq, 9);
  await assert.rejects(mokksy.verifyNoEvents(EventQuery.any(), 100), /#4 were dropped/);
  await assert.rejects(mokksy.verifyEvents(EventQuery.any(), { times: 0 }), /#4 were dropped/);
}));

test("a stalled server fails a wait instead of hanging it", () => fakeServer(true, async (mokksy) => {
  // [CLIENT-80, CLIENT-81]
  const started = performance.now();
  await assert.rejects(mokksy.awaitEvent(EventQuery.any(), 100), AssertionError);
  await assert.rejects(mokksy.verifyNoEvents(EventQuery.any(), 100), AssertionError);
  assert.ok(performance.now() - started < 5_000);
}));

test("a stalled near miss lookup still reports the count", () => fakeServer(true, async (mokksy) => {
  // [CLIENT-82]
  const stub = await mokksy.register({});
  await assert.rejects(stub.awaitRequests(1, 100),
    (e: Error) => e instanceof AssertionError && /expected 1; the unmatched requests could not be listed/.test(e.message));
}));

test("a slow server cannot stretch a wait past a second after its timeout", async () => {
  // [CLIENT-80, CLIENT-81]
  const slow = createServer((request, response) => {
    request.resume();
    setTimeout(() => response.writeHead(200, { "mokksy-journal-last-seq": "0" }).end("[]"), 600);
  });
  slow.listen(0, "127.0.0.1");
  await once(slow, "listening");
  const mokksy = new MokksyClient(`http://127.0.0.1:${(slow.address() as AddressInfo).port}`);
  try {
    for (const wait of [() => mokksy.awaitEvent(EventQuery.any(), 50), () => mokksy.verifyNoEvents(EventQuery.any(), 50)]) {
      const started = performance.now();
      await assert.rejects(wait(), AssertionError);
      assert.ok(performance.now() - started < 1_500, `took ${performance.now() - started}ms`);
    }
  } finally {
    slow.closeAllConnections();
    slow.close();
  }
});

test("a large result does not break a wait", async () => {
  // [CLIENT-80]
  const entry = { type: "request", method: "POST", path: "/p", headers: {}, receivedAtMs: 1, body: null };
  const body = JSON.stringify(Array.from({ length: 150_000 }, (_, i) => ({ ...entry, seq: i + 1 })));
  const large = createServer((request, response) => {
    request.resume();
    response.writeHead(200, { "mokksy-journal-last-seq": "150000" }).end(body);
  });
  large.listen(0, "127.0.0.1");
  await once(large, "listening");
  try {
    const mokksy = new MokksyClient(`http://127.0.0.1:${(large.address() as AddressInfo).port}`);
    const events = await mokksy.awaitEvents(EventQuery.any().where(() => true), 2);
    assert.deepEqual(events.map((e) => e.seq), [1, 2]);
  } finally {
    large.closeAllConnections();
    large.close();
  }
});

test("a query does not share its matcher values", () => {
  // [CLIENT-80]
  const codes = ["EUR"];
  const query = EventQuery.any().matchEquals("/codes", codes);
  codes.push("USD");
  assert.deepEqual(query.toWire(0, 0), { afterSeq: 0, match: [{ path: "/codes", equals: ["EUR"] }] });
});
