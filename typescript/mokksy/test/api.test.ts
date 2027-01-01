import { after, before, test } from "node:test";
import assert from "node:assert/strict";
import { AssertionError } from "node:assert";
import { Match, Mokksy, SseScript, StreamScript, type MokksyScope } from "../src/index.ts";

let server: Mokksy;

before(async () => { server = await Mokksy.start(); });
after(() => server.close());

const post = (mokksy: MokksyScope, path: string, body: object, headers: Record<string, string> = {}) =>
  fetch(mokksy.baseUrl + path, { method: "POST", headers: { "content-type": "application/json", ...headers }, body: JSON.stringify(body) });

async function scoped(block: (mokksy: MokksyScope) => Promise<void>) {
  const mokksy = server.scope();
  try {
    await block(mokksy);
  } finally {
    await mokksy.reset();
  }
}

test("start launches a server of its own, even when a URL is configured", async (context) => {
  // [CLIENT-12, CLIENT-94]
  const { MOKKSY_URL } = process.env;
  process.env.MOKKSY_URL = "http://127.0.0.1:1";
  context.after(() => { if (MOKKSY_URL === undefined) delete process.env.MOKKSY_URL; else process.env.MOKKSY_URL = MOKKSY_URL; });
  const own = await Mokksy.start();
  assert.equal((await fetch(`${own.baseUrl}/__mokksy/health`)).status, 200);
  await own.close();
  await assert.rejects(fetch(`${own.baseUrl}/__mokksy/health`));
});

test("every HTTP verb has its own stub and reply verbs", () => scoped(async (mokksy) => {
  // [CLIENT-26, CLIENT-95, CLIENT-100, CLIENT-104, CLIENT-106]
  for (const verb of ["get", "post", "put", "patch", "delete", "head", "options"] as const) {
    await mokksy[verb]("/verb").replyStatus(202, { headers: { "x-verb": verb } });
    const response = await fetch(`${mokksy.baseUrl}/verb`, { method: verb.toUpperCase() });
    assert.equal(response.status, 202);
    assert.equal(response.headers.get("x-verb"), verb);
  }
  await mokksy.get("/text").replyText("hi");
  await mokksy.get("/json").replyJson("quoted");
  await mokksy.get("/raw").reply({ body: "<a/>", headers: { "content-type": "application/xml" } });
  await mokksy.get("/down").replyError(503, { message: "down", retryAfterMs: 2_500 });
  await mokksy.get("/broken").replyError(500, { json: { code: 7 } });
  const read = async (path: string) => {
    const r = await fetch(mokksy.baseUrl + path);
    return [r.status, r.headers.get("content-type"), await r.text(), r.headers.get("retry-after")];
  };
  assert.deepEqual(await read("/text"), [200, "text/plain", "hi", null]);
  assert.deepEqual(await read("/json"), [200, "application/json", '"quoted"', null]);
  assert.deepEqual(await read("/raw"), [200, "application/xml", "<a/>", null]);
  assert.deepEqual(await read("/down"), [503, "text/plain", "down", "3"]);
  assert.deepEqual(await read("/broken"), [500, "application/json", '{"code":7}', null]);
}));

test("matchers of every kind hold together, in any order", () => scoped(async (mokksy) => {
  // [CLIENT-21, CLIENT-96, CLIENT-97, CLIENT-99]
  const stub = await mokksy.post("/orders").named("urgent").body("/note", Match.contains("urg"))
    .body("/ref", Match.matches("o-[0-9]+")).body("/total", Match.near(0.7)).body("/tags", ["a"])
    .query("dryRun", "true").header("x-tenant", "t").bodyContains("urg").replyStatus(204);
  const body = { note: "urgent", ref: "o-1", total: 0.699999988, tags: ["a"] };

  assert.equal((await post(mokksy, "/orders", body, { "x-tenant": "t" })).status, 404);
  assert.equal((await post(mokksy, "/orders?dryRun=true", { ...body, ref: "o-1x" }, { "x-tenant": "t" })).status, 404);
  assert.equal((await post(mokksy, "/orders?dryRun=true", body, { "x-tenant": "t" })).status, 204);
  assert.equal(stub.name, "urgent");
}));

test("priority decides between equal stubs, and an error has priority 1", () => scoped(async (mokksy) => {
  // [CLIENT-99, CLIENT-105]
  const status = async (path: string) => (await post(mokksy, path, {})).status;
  await mokksy.post("/a").replyStatus(200);
  await mokksy.post("/a").replyError(500, { message: "m" });
  await mokksy.post("/b").replyStatus(200);
  await mokksy.post("/b").priority(0).replyError(500, { message: "m" });
  await mokksy.post("/c").priority(2).replyStatus(200);
  await mokksy.post("/c").replyError(500, { message: "m" });
  assert.deepEqual([await status("/a"), await status("/b"), await status("/c")], [500, 200, 200]);
}));

test("verify, verifyAtLeast and verifyNever count the requests served", () => scoped(async (mokksy) => {
  // [CLIENT-107, CLIENT-34]
  const stub = await mokksy.post("/counted").replyStatus(200);
  await stub.verifyNever();
  await stub.verifyAtLeast(0);
  await post(mokksy, "/counted", {});
  await post(mokksy, "/counted", {});
  await stub.verify(2);
  await stub.verifyAtLeast(1);
  await assert.rejects(stub.verifyAtLeast(3), (e: unknown) =>
    e instanceof AssertionError && /served 2 request\(s\), expected at least 3/.test(e.message));
  await assert.rejects(stub.verifyNever(), /served 2 request\(s\), expected 0/);
  await assert.rejects(stub.verifyAtLeast(-1), TypeError);
}));

test("closing a scope with an unfinished stub resets it, then names the line", async () => {
  // [CLIENT-110]
  const scope = server.scope();
  const stub = await scope.post("/x").replyStatus(200);
  scope.openai.chat().model("m");
  await assert.rejects(scope.close(), (e: Error) => {
    assert.match(e.message, /^Unfinished stub/);
    assert.match(e.message, /api\.test\.ts:\d+/);
    assert.equal(e.message.split("\n").length, 2);
    return true;
  });
  assert.equal(await stub.remove(), false);
  await scope.close();
});

test("a stub whose reply was rejected stays unfinished", async () => {
  // [CLIENT-110]
  for (const rejected of [
    (s: typeof server) => s.get("/x").replyText("x", { delayMs: -1 }),
    (s: typeof server) => s.get("/x").replyError(399, { message: "m" }),
  ]) {
    const scope = server.scope();
    await assert.rejects(rejected(scope as typeof server), RangeError);
    await assert.rejects(scope.close(), /^Error: Unfinished stub/);
    await scope.close();
  }
});

test("a builder that was extended or answered is finished", async () => {
  // [CLIENT-110]
  const scope = server.scope();
  const prefix = scope.openai.chat().model("m");
  await prefix.userMessageContains("a").replyText("a");
  const ws = scope.webSocket("/ws");
  await ws.onMessage().reply(new StreamScript());
  await scope.stream("/s").framing("ndjson").replyLive();
  await scope.close();
});

test("a discarded onOpen() leaves its WebSocket stub unfinished", async () => {
  // [CLIENT-110, CLIENT-114]
  const scope = server.scope();
  scope.webSocket("/ws").onOpen();
  await assert.rejects(scope.close(), /api\.test\.ts/);
});

// Node 22 cannot parse `await using`, so the statement is compiled at run time
test("await using keeps the test failure beside the unfinished stub", { skip: Number(process.versions.node.split(".")[0]) < 24 }, async () => {
  // [CLIENT-111]
  const scope = server.scope();
  scope.get("/unfinished");
  const AsyncFunction = (async () => {}).constructor as new (...args: string[]) => (s: MokksyScope) => Promise<void>;
  await assert.rejects(new AsyncFunction("s", "await using used = s; throw new Error('the test failed');")(scope), (e: any) => {
    assert.equal(e.name, "SuppressedError");
    assert.match(e.error.message, /^Unfinished stub/);
    assert.equal(e.suppressed.message, "the test failed");
    return true;
  });
});

test("a script sends, then ends, over a live and a scripted stream", () => scoped(async (mokksy) => {
  // [CLIENT-112, CLIENT-113]
  await mokksy.sse("/script").replyScript(new SseScript({ chunkDelayMs: 1 }).send("a").send("b"));
  assert.equal(await (await post(mokksy, "/script", {})).text(), "data: a\n\ndata: b\n\n");
  const stub = await mokksy.sse("/live").replyLive();
  const response = await post(mokksy, "/live", {});
  const live = await stub.awaitConnection(5_000);
  await (await live.send("hello")).close();
  assert.equal(await response.text(), "data: hello\n\n");
}));

test("priority replaces only the number: an error still ties with the reply on conditions", () => scoped(async (mokksy) => {
  // [CLIENT-105]
  const status = async (model: string) => (await post(mokksy, "/v1/chat/completions", { model, messages: [] })).status;
  const chat = (model: string) => mokksy.openai.chat().model(model);
  // a full tie goes to the stub registered first
  await chat("error-first").priority(0).replyError(500, { message: "m" });
  await chat("error-first").replyText("ok");
  await chat("reply-first").replyText("ok");
  await chat("reply-first").priority(0).replyError(500, { message: "m" });
  assert.deepEqual([await status("error-first"), await status("reply-first")], [500, 200]);
  // on Gemini the reply's exact path beats the error's regex path
  const gemini = () => mokksy.gemini.generateContent().model("g");
  await gemini().priority(0).replyError(500, { message: "m" });
  await gemini().replyText("ok");
  assert.equal((await post(mokksy, "/v1/models/g:generateContent", {})).status, 200);
}));

test("a custom error body wins with as many conditions as the competing reply", () => scoped(async (mokksy) => {
  // [CLIENT-104, CLIENT-105]
  await mokksy.openai.chat().model("m").replyText("ok");
  await mokksy.post("/v1/chat/completions").body("/model", "m").body("/messages/0/role", "user")
    .replyError(400, { json: { error: { code: "context_length_exceeded" } } });
  const response = await post(mokksy, "/v1/chat/completions", { model: "m", messages: [{ role: "user", content: "x" }] });
  assert.equal(response.status, 400);
}));

test("an unfinished stub fails only its own scope", async () => {
  // [CLIENT-110]
  const [a, b] = [server.scope(), server.scope()];
  a.get("/unfinished");
  await b.get("/done").replyStatus(200);
  await b.close();
  await assert.rejects(a.close(), /^Error: Unfinished stub/);
});

test("retryMs that is not a count is refused, in a script and live", () => scoped(async (mokksy) => {
  // [CLIENT-60, CLIENT-63]
  const stub = await mokksy.sse("/live").replyLive();
  const response = await post(mokksy, "/live", {});
  const live = await stub.awaitConnection(5_000);
  for (const retryMs of [NaN, Infinity, -1, 0.5]) {
    assert.throws(() => new SseScript().send("x", { retryMs }), RangeError);
    await assert.rejects(live.send("x", { retryMs }), RangeError);
    await assert.rejects(live.error("x", { retryMs }), RangeError);
  }
  await live.close();
  assert.equal(await response.text(), "");
}));

test("a live stream sends an event name as a script does", () => scoped(async (mokksy) => {
  // [CLIENT-113, CLIENT-63]
  const stub = await mokksy.sse("/live").replyLive();
  const response = await post(mokksy, "/live", {});
  const live = await stub.awaitConnection(5_000);
  await (await live.send("hello", { event: "greeting" })).close();
  assert.equal(await response.text(), "event: greeting\ndata: hello\n\n");
}));
