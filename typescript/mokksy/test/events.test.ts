import { after, before, test } from "node:test";
import assert from "node:assert/strict";
import { AssertionError } from "node:assert";
import { createServer } from "node:http";
import { once } from "node:events";
import type { AddressInfo } from "node:net";
import { setTimeout as delay } from "node:timers/promises";
import {
  EventQuery, MokksyClient, MokksyServer, RequestEvent, ResponseEvent, StreamScript,
} from "../src/index.ts";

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

  const all = (await mokksy.events(EventQuery.any())).filter((e) => e instanceof RequestEvent);
  assert.deepEqual(all.map((e) => e.request.path), [pay, pay, ship]);
  const seqs = async (query: EventQuery) => (await mokksy.events(query)).map((e) => e.seq);
  assert.deepEqual(await seqs(EventQuery.request(pay).matchEquals("/amount", 20)), [all[1].seq]);
  assert.deepEqual(await seqs(EventQuery.any().matchContains("/note", "first")), [all[0].seq]);
  assert.deepEqual(await seqs(EventQuery.any().matchNear("/amount", 10)), [all[0].seq]);
  assert.deepEqual((await mokksy.events(EventQuery.any().stub(stub))).map((e) => e.type),
    ["request", "response", "request", "response"]);
  const after = await seqs(EventQuery.any().after(all[1]));
  assert.ok(after.includes(all[2].seq));
  assert.ok(after.every((seq) => seq > all[1].seq));
  assert.deepEqual(await seqs(EventQuery.any().where((e) => e.request?.body("/amount") === 20)), [all[1].seq]);
  const matching = await mokksy.events(EventQuery.request(pay)
    .where((event) => event.request.body("/amount") === 20)
    .where((event) => event.body("/note") === undefined));
  assert.deepEqual(matching.map((event) => event.body()), [{ amount: 20 }]);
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
      ? [{ seq: 9, exchange: 9, type: "request", method: "POST", path: "/late", headers: {}, timestampMs: 1, body: null }]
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

test("an order not found after a drop is unknown", () => fakeServer(false, async (mokksy) => {
  // [CLIENT-91]
  const late = EventQuery.request("/late");
  await assert.rejects(mokksy.awaitOrder([late, late], 500),
    /No event request \/late after #9[\s\S]*#4 were dropped[\s\S]*result is unknown/);
}));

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
  const entry = { type: "request", method: "POST", path: "/p", headers: {}, timestampMs: 1, body: null };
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

test("typed queries return the events of an exchange", () => scoped(async (mokksy, post, pay) => {
  // [CLIENT-88, CLIENT-89, CLIENT-90, CLIENT-92]
  await mokksy.register({ path: pay, recordResponse: true,
    respond: { kind: "raw", status: 202, body: '{"ok":true}', contentType: "application/json" } });
  await post(pay, { amount: 10 });

  const request = await mokksy.awaitEvent(EventQuery.request(pay));
  const response = await mokksy.awaitEvent(EventQuery.response().exchange(request).status(202));

  assert.equal(response.status, 202);
  assert.equal(response.body("/ok"), true);
  assert.equal(response.exchange, request.seq);
  assert.equal(response.request, null);
  assert.deepEqual((await mokksy.events(EventQuery.any().exchange(request))).map((e) => e.constructor),
    [RequestEvent, ResponseEvent]);
}));

test("a streamed reply has chunks and an end", () => scoped(async (mokksy, post, pay) => {
  // [CLIENT-89, CLIENT-90, CLIENT-92]
  await mokksy.stream(pay).recordResponse(true).replyScript(new StreamScript().chunk("a").abort(10));
  const sent = post(pay, {}).catch(() => {});

  const close = await mokksy.awaitEvent(EventQuery.connectionClosed().path(pay));
  const chunk = await mokksy.awaitEvent(EventQuery.streamChunk().stream(close.stream!));

  assert.equal(close.aborted, true);
  assert.equal(close.handshake, null);
  assert.equal(chunk.body(), "a");
  assert.equal(chunk.handshake, null);
  await sent;
}));

test("awaitOrder waits for each query in turn", () => scoped(async (mokksy, post, pay, ship) => {
  // [CLIENT-91]
  await mokksy.register({ path: pay, respond: { kind: "raw" } });
  const sent = delay(100).then(() => post(pay, {})).then(() => post(ship, {}));

  const events = await mokksy.awaitOrder(
    [EventQuery.request(pay), EventQuery.response().path(pay), EventQuery.request(ship)]);
  await sent;

  assert.deepEqual(events.map((e) => [e.type, e.path]), [["request", pay], ["response", pay], ["request", ship]]);
  await assert.rejects(mokksy.awaitOrder([EventQuery.request(ship), EventQuery.request(pay)], 100),
    (e: Error) => e instanceof AssertionError && e.message.includes(`No event request ${pay} after #`));
}));

test("a webhook reply keeps the webhook as its request", () => scoped(async (mokksy, post, pay, ship) => {
  // [CLIENT-88, CLIENT-89]
  await mokksy.register({ path: pay, respond: { kind: "raw" }, then: [{ action: "webhook", url: mokksy.baseUrl + ship }] });
  await post(pay, {});

  const reply = await mokksy.awaitEvent(EventQuery.webhookReply());

  assert.equal(reply.request.path, reply.path);
  assert.ok(reply.path.endsWith(ship), reply.path);
}));

test("the queries of an order share one timeout", async () => {
  // [CLIENT-91]
  const event = { seq: 9, exchange: 9, type: "request", method: "POST", path: "/p", headers: {}, timestampMs: 1, body: null };
  const slow = createServer((request, response) => {
    request.resume();
    setTimeout(() => response.writeHead(200, { "mokksy-journal-last-seq": "9" }).end(JSON.stringify([event])), 700);
  });
  await once(slow.listen(0, "127.0.0.1"), "listening");
  try {
    const mokksy = new MokksyClient(`http://127.0.0.1:${(slow.address() as AddressInfo).port}`);
    await assert.rejects(mokksy.awaitOrder([EventQuery.any(), EventQuery.any()], 100), AssertionError);
  } finally {
    slow.closeAllConnections();
    slow.close();
  }
});
