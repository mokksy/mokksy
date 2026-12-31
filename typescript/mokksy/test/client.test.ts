import { after, before, test } from "node:test";
import assert from "node:assert/strict";
import { once } from "node:events";
import { createServer as createHttpServer, request } from "node:http";
import { createServer, type AddressInfo } from "node:net";
import { AssertionError } from "node:assert";
import {
  geminiPath, GeminiStub, MokksyClient, MokksyServer, type GeminiVertex,
} from "../src/index.ts";
import { execFile } from "node:child_process";
import { mkdtemp, readFile, rm, writeFile } from "node:fs/promises";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { setTimeout as delay } from "node:timers/promises";
import { promisify } from "node:util";
import { Stub, type RegisteredStub } from "../src/stub.ts";
import { StreamScript } from "../src/streams.ts";

let server: MokksyServer;
let mokksy: MokksyClient;

test("near matcher omits only the default epsilon", async () => {
  // [CLIENT-28, SRV-51]
  let sent: object = {};
  const stub = new Stub({ register: async (value) => { sent = value; return {} as RegisteredStub; } }, "/test");
  await stub.matchNear("/a", 1).matchNear("/b", 1, 1e-6).matchNear("/c", 1, 0).replyError(400, "bad");
  assert.deepEqual((sent as { match: object[] }).match, [
    { path: "/a", near: 1 }, { path: "/b", near: 1 }, { path: "/c", near: 1, epsilon: 0 },
  ]);
});

test("scripted streams send chunks, errors and aborts", async () => {
  // [CLIENT-60]
  const s = mokksy.scope();
  try {
    await s.stream("/script").replyScript(new StreamScript().chunk("first").error("oops").chunk("last"));
    const response = await fetch(s.baseUrl + "/script", { method: "POST" });
    assert.equal(response.status, 200);
    assert.equal(await response.text(), "data: first\n\nevent: error\ndata: oops\n\ndata: last\n\n");
    await s.stream("/script-abort").replyScript(new StreamScript().chunk("first").abort());
    const aborted = await fetch(s.baseUrl + "/script-abort", { method: "POST" });
    assert.equal(aborted.status, 200);
    await assert.rejects(aborted.text());
  } finally {
    await s.reset();
  }
});

test("awaitLiveStream waits for a GET stream and sends live commands", async () => {
  // [CLIENT-61, CLIENT-63]
  const s = mokksy.scope();
  const path = `/live-${crypto.randomUUID()}`;
  const controller = new AbortController();
  try {
    await s.register({ method: "GET", path, respond: { kind: "live" } });
    const responsePromise = fetch(s.baseUrl + path, { signal: controller.signal });
    const livePromise = s.awaitLiveStream(path, 2_000);
    const live = await livePromise;
    const response = await responsePromise;
    await live.chunk("hello");
    await live.error("boom");
    await live.close();
    assert.equal(await response.text(), "data: hello\n\nevent: error\ndata: boom\n\n");
    const abortPath = `${path}-abort`;
    await s.register({ method: "GET", path: abortPath, respond: { kind: "live" } });
    const abortResponse = await fetch(s.baseUrl + abortPath);
    const abortStream = await s.awaitLiveStream(abortPath, 2_000);
    await abortStream.abort();
    await assert.rejects(abortResponse.text());
  } finally {
    controller.abort();
    await s.reset();
  }
});

test("awaitLiveStream timeout bounds the wait", async () => {
  // [CLIENT-62]
  const s = mokksy.scope();
  try {
    await assert.rejects(s.awaitLiveStream("/never-opened", 30), /No live stream opened/);
  } finally {
    await s.reset();
  }
});

test("awaitLiveStream timeout includes a stalled server response", async () => {
  // [CLIENT-62]
  const http = createHttpServer(() => {});
  http.listen(0, "127.0.0.1");
  await once(http, "listening");
  const address = http.address() as AddressInfo;
  try {
    await assert.rejects(new MokksyClient(`http://127.0.0.1:${address.port}`).awaitLiveStream("/events", 30), /No live stream opened/);
  } finally {
    http.close();
    await once(http, "close");
  }
});

test("live stream commands report server rejection", async () => {
  // [CLIENT-63]
  const http = createHttpServer((request, response) => {
    if (request.url?.startsWith("/__mokksy/streams?")) {
      response.writeHead(200, { "content-type": "application/json" }).end('[{"id":"stream-1"}]');
    } else {
      response.writeHead(500).end("refused");
    }
  });
  http.listen(0, "127.0.0.1");
  await once(http, "listening");
  const address = http.address() as AddressInfo;
  try {
    const live = await new MokksyClient(`http://127.0.0.1:${address.port}`).awaitLiveStream("/events", 100);
    await assert.rejects(live.chunk("hello"), (error) => error instanceof Error && error.message.includes("500 refused"));
  } finally {
    http.close();
    await once(http, "close");
  }
});

const BIN = process.env.MOKKSY_BIN ?? new URL("../../../rust/target/debug/mokksy", import.meta.url).pathname;

before(async () => {
  server = await MokksyServer.start(BIN);
  mokksy = new MokksyClient(server.baseUrl);
});
after(() => server.close());

test("builder methods return copies, so a prefix can be reused", async () => {
  // [CLIENT-93]
  const sent: any[] = [];
  const registry = { register: async (value: object) => { sent.push(structuredClone(value)); return {} as RegisteredStub; } };
  const payloads = async (prefix: any, derive: (p: any) => any, reply: (p: any) => Promise<unknown>) => {
    await reply(prefix);
    await reply(derive(prefix));
    await reply(prefix);
    const [before, derived, after] = sent.splice(0);
    assert.notDeepEqual(derived, before);
    assert.deepEqual(after, before);
  };
  const client = new MokksyClient("http://mokksy.invalid");
  const register = client.register;
  client.register = registry.register;
  try {
    const text = (p: any) => p.replyText("x");
    await payloads(client.openaiChat().model("m"), (p) => p.once().header("h", "1").userMessageContains("u")
      .toolCall("t").finishReason("length").delay(1).delayBetweenChunks(1).recordResponse(true), text);
    await payloads(client.gemini("m").toolCall("a"),
      (p) => p.toolCall("b").part({ text: "p" }).safetyRating("c", "LOW").usage({ totalTokenCount: 1 }).finishReason("MAX_TOKENS"), text);
    await payloads(client.openaiModeration().category("a", 1), (p) => p.category("b", 1), (p) => p.replyFlagged(true));
    await payloads(client.webSocket("/ws").replyHeader("a", "1"),
      (p) => p.replyHeader("b", "2").onOpen(new StreamScript().chunk("hi")), (p) => p.replyWebSocket());
    await payloads(client.stream("/s"), (p) => p.framing("ndjson"), (p) => p.replyLive());
    await payloads(client.a2a(), (p) => p.responseId(1).method("m"), (p) => p.replyResult({}));
  } finally {
    client.register = register;
  }
  class OwnStub extends GeminiStub {}
  assert.ok(new OwnStub(registry, "/m", "m").once().temperature(1) instanceof OwnStub);
});

test("closing a scope removes its stubs and journal, and leaves the server running", async () => {
  // [CLIENT-51]
  const s = mokksy.scope();
  const stub = await s.openaiChat().model("closed").replyText("x");
  await chat(s.baseUrl, "closed", "hi");
  await s.close();
  await s.close();
  assert.equal(await stub.remove(), false);
  assert.deepEqual(await s.requests(), []);
  assert.equal((await fetch(`${server.baseUrl}/__mokksy/health`)).status, 200);
});

// Node 22 cannot parse `await using`, so the statement is compiled at run time
test("await using closes a scope", { skip: Number(process.versions.node.split(".")[0]) < 24 }, async () => {
  // [CLIENT-51]
  const s = mokksy.scope();
  const stub = await s.openaiChat().replyText("x");
  const AsyncFunction = (async () => {}).constructor as new (...args: string[]) => (scope: MokksyClient) => Promise<void>;
  await new AsyncFunction("scope", "await using used = scope;")(s);
  assert.equal(await stub.remove(), false);
});

test("closing a client that owns a server resolves once the process has exited", async () => {
  // [CLIENT-11]
  const own = await MokksyClient.open({ binary: BIN });
  await own[Symbol.asyncDispose]();
  await assert.rejects(fetch(`${own.baseUrl}/__mokksy/health`));
  await own.close();
});

test("open connects to an explicit URL and does not own it", async () => {
  // [CLIENT-12]
  const client = await MokksyClient.open({ url: server.baseUrl, binary: "/no/such/mokksy" });
  await client.close();
  assert.equal((await fetch(`${server.baseUrl}/__mokksy/health`)).status, 200);
});

test("open rejects invalid URLs", async () => {
  // [CLIENT-12]
  await assert.rejects(MokksyClient.open({ url: "" }));
});

test("open reads environment settings and explicit URL wins", async () => {
  // [CLIENT-12]
  const moduleUrl = new URL("../src/client.ts", import.meta.url).href;
  const script = `import { MokksyClient } from ${JSON.stringify(moduleUrl)};
    const client = await MokksyClient.open({ url: process.argv[1] });
    console.log(client.baseUrl); await client.close();`;
  const { stdout } = await promisify(execFile)(process.execPath, ["--input-type=module", "-e", script, server.baseUrl], {
    env: { ...process.env, MOKKSY_URL: "http://127.0.0.1:1", MOKKSY_BIN: "/no/such/mokksy" },
  });
  assert.equal(stdout.trim(), server.baseUrl);
  assert.equal((await fetch(`${server.baseUrl}/__mokksy/health`)).status, 200);
});

test("open rejects an unreachable environment URL", async () => {
  // [CLIENT-12]
  const moduleUrl = new URL("../src/client.ts", import.meta.url).href;
  const script = `import { MokksyClient } from ${JSON.stringify(moduleUrl)}; await MokksyClient.open();`;
  await assert.rejects(promisify(execFile)(process.execPath, ["--input-type=module", "-e", script], {
    env: { ...process.env, MOKKSY_URL: "http://127.0.0.1:1", MOKKSY_BIN: BIN },
  }));
});

test("open explicit binary overrides the environment binary and owns the process", async () => {
  // [CLIENT-12, CLIENT-13]
  const moduleUrl = new URL("../src/client.ts", import.meta.url).href;
  const script = `import assert from "node:assert/strict";
    import { MokksyClient } from ${JSON.stringify(moduleUrl)};
    const client = await MokksyClient.open({ binary: process.argv[1] });
    try {
      const response = await fetch(client.baseUrl + "/__mokksy/health");
      assert.equal(response.status, 200);
    } finally {
      await client.close();
    }`;
  const env: NodeJS.ProcessEnv = { ...process.env, MOKKSY_BIN: "/no/such/mokksy" };
  delete env.MOKKSY_URL;
  await promisify(execFile)(process.execPath, ["--input-type=module", "-e", script, BIN], { env });
});

const chat = (baseUrl: string, model: string, user: string) =>
  fetch(`${baseUrl}/v1/chat/completions`, {
    method: "POST",
    headers: { "content-type": "application/json" },
    body: JSON.stringify({ model, messages: [{ role: "user", content: user }] }),
  });

test("once stubs serve a single request, then 404 is journaled", async () => {
  // [SRV-61, CLIENT-21]
  const model = `gpt-${crypto.randomUUID()}`;
  const s = mokksy.scope();
  try {
    await s.openaiChat().model(model).once().replyText("only once");
    assert.equal((await chat(s.baseUrl, model, "1")).status, 200);
    assert.equal((await chat(s.baseUrl, model, "2")).status, 404);
    const unmatched = await s.unmatchedRequests();
    assert.ok(unmatched.some((r) => r.body("/model") === model));
    await s.reset();
    await s.verifyNoUnexpectedRequests();
  } finally {
    await s.reset();
  }
});

test("removeStub and unknown kind", async () => {
  // [CLIENT-22, CLIENT-32]
  const model = `gpt-${crypto.randomUUID()}`;
  const stub = await mokksy.openaiChat().model(model).replyText("x");
  assert.equal(await stub.remove(), true);
  assert.equal(await stub.remove(), false);
  await assert.rejects(mokksy.register({ path: "/x", respond: { kind: "nope" } }), /unknown respond.kind/);
});

test("a header named __proto__ is required like any other header", async () => {
  // [CLIENT-21]
  const scoped = mokksy.scope();
  const path = "/headers";
  try {
    await scoped.mcp(path).header("__proto__", "expected").replyError(418, "matched", "text/plain");
    const url = scoped.baseUrl + path;
    const withoutHeader = await fetch(url, { method: "POST" });
    // Node 24 fetch drops this header. Send it as a raw header pair.
    const withHeader = await new Promise<number | undefined>((resolve, reject) => {
      request(url, { method: "POST", headers: ["__proto__", "expected"] }, (response) => {
        response.resume();
        resolve(response.statusCode);
      }).on("error", reject).end();
    });

    assert.equal(withoutHeader.status, 404);
    assert.equal(withHeader, 418);
  } finally {
    await scoped.reset();
  }
});

test("echoes a string JSON-RPC id", async () => {
  // [SRV-88, CLIENT-20]
  const path = `/mcp-${crypto.randomUUID()}`;
  await mokksy.mcp(path).method("resources/read").replyRpcError(-32002, "Resource not found");
  const res = await fetch(mokksy.baseUrl + path, {
    method: "POST",
    headers: { "content-type": "application/json" },
    body: JSON.stringify({ jsonrpc: "2.0", id: "abc", method: "resources/read", params: {} }),
  });
  assert.equal(((await res.json()) as any).id, "abc");
});

test("a client connects to a running server by URL", async () => {
  // [CLIENT-10]
  const path = `/remote-${crypto.randomUUID()}`;
  const remote = await MokksyClient.connect(`${mokksy.baseUrl}/`);
  await remote.register({ method: "GET", path, respond: { kind: "raw", body: "hi" } });
  assert.equal(await (await fetch(`${mokksy.baseUrl}${path}`)).text(), "hi");
});

test("connecting to nothing fails", async () => {
  // [CLIENT-10]
  // a port that was just free; fetch refuses low ports like 1 without even trying
  const server = createServer().listen(0);
  await once(server, "listening");
  const { port } = server.address() as AddressInfo;
  server.close();
  await assert.rejects(MokksyClient.connect(`http://127.0.0.1:${port}`), (e: Error) =>
    /Cannot reach mokksy/.test(e.message) && /ECONNREFUSED/.test(String((e.cause as Error).cause)));
});

test("unmatched stubs are reported", async () => {
  // [CLIENT-41]
  const own = await MokksyServer.start(BIN);
  try {
    const isolated = new MokksyClient(own.baseUrl);
    await isolated.register({ path: "/ping", respond: { kind: "raw" } });
    await assert.rejects(isolated.verifyNoUnmatchedStubs(), /ping/);

    await fetch(`${isolated.baseUrl}/ping`);
    await isolated.verifyNoUnmatchedStubs();
  } finally {
    await own.close();
  }
});

test("verify passes for the expected count and fails with the near misses", async () => {
  // [CLIENT-30, CLIENT-31, CLIENT-34]
  const model = `gpt-${crypto.randomUUID()}`;
  const s = mokksy.scope();
  try {
    const stub = await s.openaiChat().model(model).replyText("hi");
    await stub.verify({ times: 0 });
    assert.equal((await chat(s.baseUrl, model, "1")).status, 200);
    await stub.verify({ times: 1 });
    // a request to the stub's path that fails one condition: the model
    await chat(s.baseUrl, "other-model", "2");
    await assert.rejects(stub.verify({ times: 2 }), (e: unknown) => {
      assert.ok(e instanceof AssertionError);
      assert.equal(e.actual, 1);
      assert.equal(e.expected, 2);
      assert.match(e.message, /POST \/v1\/chat\/completions/);
      assert.match(e.message, /model/);
      return true;
    });
    await assert.rejects(stub.verify({ times: -1 }), TypeError);
    await assert.rejects(stub.verify({ times: 1.5 }), TypeError);
  } finally {
    await s.reset();
  }
});

test("verify says when nothing came close", async () => {
  // [CLIENT-34]
  const s = mokksy.scope();
  try {
    const stub = await s.openaiChat().model(`gpt-${crypto.randomUUID()}`).replyText("hi");
    await assert.rejects(stub.verify({ times: 1 }), /no unmatched request came close to this stub/);
  } finally {
    await s.reset();
  }
});

test("a consumed once stub is still counted", async () => {
  // [CLIENT-30, CLIENT-31, CLIENT-34]
  const model = `gpt-${crypto.randomUUID()}`;
  const s = mokksy.scope();
  try {
    const stub = await s.openaiChat().model(model).once().replyText("once");
    await chat(s.baseUrl, model, "1");
    assert.equal(await stub.matchCount(), 1);
    assert.equal((await stub.requests()).length, 1);
    await stub.verify({ times: 1 });
  } finally {
    await s.reset();
  }
});

test("a recorded request resolves RFC 6901 body pointers", async () => {
  // [CLIENT-35]
  const model = `gpt-${crypto.randomUUID()}`;
  const s = mokksy.scope();
  try {
    const stub = await s.openaiChat().model(model).replyText("hi");
    await chat(s.baseUrl, model, "Tallinn");
    const [recorded] = await stub.requests();
    assert.equal(recorded.method, "POST");
    assert.equal(recorded.matchedStub, stub.id);
    assert.equal(recorded.scope, s.baseUrl.split("/").pop());
    assert.equal(recorded.body("/messages/0/content"), "Tallinn");
    assert.equal(recorded.body("/model"), model);
    assert.equal(recorded.body("/messages/5"), undefined);
    assert.equal(recorded.body("/messages/length"), undefined);
    assert.equal(recorded.body("/messages/00"), undefined);
    assert.equal(recorded.body("/nope/deeper"), undefined);
    assert.equal(recorded.body("/__proto__"), undefined);
    assert.equal(recorded.body("/mo~del"), undefined);
    assert.deepEqual(recorded.body(""), recorded.body());
  } finally {
    await s.reset();
  }
});

test("verifyNoUnexpectedRequests throws an AssertionError listing the requests", async () => {
  // [CLIENT-40]
  const s = mokksy.scope();
  try {
    await s.verifyNoUnexpectedRequests();
    await fetch(`${s.baseUrl}/nothing-here?x=1`);
    await assert.rejects(s.verifyNoUnexpectedRequests(), (e: unknown) => {
      assert.ok(e instanceof AssertionError);
      assert.equal(e.actual, 1);
      assert.equal(e.expected, 0);
      assert.match(e.message, /GET \/nothing-here\?x=1/);
      return true;
    });
  } finally {
    await s.reset();
  }
});

test("verifyNoUnmatchedStubs throws an AssertionError for a stub that matched nothing", async () => {
  // [CLIENT-41]
  const s = mokksy.scope();
  try {
    const stub = await s.openaiChat().model(`gpt-${crypto.randomUUID()}`).replyText("hi");
    await assert.rejects(s.verifyNoUnmatchedStubs(), (e: unknown) => {
      assert.ok(e instanceof AssertionError);
      assert.equal(e.actual, 1);
      assert.equal(e.expected, 0);
      assert.ok(e.message.includes(stub.id));
      return true;
    });
  } finally {
    await s.reset();
  }
});

const post = (url: string, body: object) =>
  fetch(url, { method: "POST", headers: { "content-type": "application/json" }, body: JSON.stringify(body) });

test("OpenAI chat streaming and buffered stubs for one model do not collide", async () => {
  // [CLIENT-36]
  const model = `gpt-${crypto.randomUUID()}`;
  const s = mokksy.scope();
  try {
    await s.openaiChat().model(model).replyText("buffered");
    await s.openaiChat().model(model).replyStream(["streamed"]);
    const url = `${s.baseUrl}/v1/chat/completions`;
    const messages = [{ role: "user", content: "hi" }];
    const plain = await (await post(url, { model, messages })).json() as { choices: { message: { content: string } }[] };
    assert.equal(plain.choices[0].message.content, "buffered");
    const explicit = await post(url, { model, messages, stream: false });
    assert.equal((await explicit.json() as typeof plain).choices[0].message.content, "buffered");
    const streamed = await post(url, { model, messages, stream: true });
    assert.match(streamed.headers.get("content-type") ?? "", /text\/event-stream/);
    assert.match(await streamed.text(), /streamed/);
  } finally {
    await s.reset();
  }
});

test("Anthropic streaming and buffered stubs for one model do not collide", async () => {
  // [CLIENT-36]
  const model = `claude-${crypto.randomUUID()}`;
  const s = mokksy.scope();
  try {
    await s.anthropicMessages().model(model).replyText("buffered");
    await s.anthropicMessages().model(model).replyStream(["streamed"]);
    const url = `${s.baseUrl}/v1/messages`;
    const messages = [{ role: "user", content: "hi" }];
    const plain = await (await post(url, { model, messages, max_tokens: 5, stream: false })).json() as { content: { text: string }[] };
    assert.equal(plain.content[0].text, "buffered");
    const streamed = await post(url, { model, messages, max_tokens: 5, stream: true });
    assert.match(streamed.headers.get("content-type") ?? "", /text\/event-stream/);
    assert.match(await streamed.text(), /streamed/);
  } finally {
    await s.reset();
  }
});

test("temperature 0.7 matches the f32 value 0.699999988 on chat and responses stubs", async () => {
  // [CLIENT-36]
  const model = `gpt-${crypto.randomUUID()}`;
  const s = mokksy.scope();
  try {
    await s.openaiChat().model(model).temperature(0.7).topP(0.9).replyText("chat");
    await s.openaiResponses().model(model).temperature(0.7).replyText("resp");
    const chat = await post(`${s.baseUrl}/v1/chat/completions`, {
      model, messages: [{ role: "user", content: "hi" }], temperature: 0.699999988, top_p: 0.899999976,
    });
    assert.equal(chat.status, 200);
    const resp = await post(`${s.baseUrl}/v1/responses`, { model, input: "hi", temperature: 0.699999988 });
    assert.equal(resp.status, 200);
    const off = await post(`${s.baseUrl}/v1/chat/completions`, {
      model, messages: [{ role: "user", content: "hi" }], temperature: 0.71, top_p: 0.9,
    });
    assert.equal(off.status, 404);
  } finally {
    await s.reset();
  }
});

test("a specific replyError beats a generic replyText for the same model", async () => {
  // [CLIENT-36]
  const model = `gpt-${crypto.randomUUID()}`;
  const s = mokksy.scope();
  try {
    await s.openaiChat().model(model).replyText("generic");
    await s.openaiChat().model(model).userMessageContains("boom").replyError(500, "{}");
    const url = `${s.baseUrl}/v1/chat/completions`;
    const ask = (content: string) => post(url, { model, messages: [{ role: "user", content }] });
    assert.equal((await ask("boom")).status, 500);
    assert.equal((await ask("fine")).status, 200);
  } finally {
    await s.reset();
  }
});

test("replyError with the same filters beats replyText and replyStream", async () => {
  // [CLIENT-36]
  const model = `gpt-${crypto.randomUUID()}`;
  const s = mokksy.scope();
  try {
    await s.openaiChat().model(model).replyText("fine");
    await s.openaiChat().model(model).replyError(500, "{}");
    const status = (await post(`${s.baseUrl}/v1/chat/completions`, { model, messages: [] })).status;
    assert.equal(status, 500);
  } finally {
    await s.reset();
  }
});

test("shared reuses one server until stopShared", async () => {
  // [CLIENT-65]
  const first = await MokksyClient.shared({ url: server.baseUrl });
  const second = await MokksyClient.shared();
  assert.equal(second.baseUrl, first.baseUrl);
  await first.close();
  assert.equal((await fetch(`${server.baseUrl}/__mokksy/health`)).status, 200);
  await MokksyClient.stopShared();
});

class CustomClient extends MokksyClient {
  static override defaultBinary() { return BIN; }
  custom() { return "custom"; }
}

test("a bare after hook stops the base class shared server", async (context) => {
  // [CLIENT-65]
  const { MOKKSY_URL } = process.env;
  delete process.env.MOKKSY_URL;
  const close = context.mock.fn();
  const start = context.mock.method(MokksyServer, "start", async () =>
    Object.assign(Object.create(MokksyServer.prototype), { baseUrl: server.baseUrl, close, unref() {} }));
  try {
    await context.test("suite with shared server cleanup", async (suite) => {
      await MokksyClient.shared();
      suite.after(MokksyClient.stopShared);
    });
    assert.equal(close.mock.callCount(), 1);
    await MokksyClient.shared();
    assert.equal(start.mock.callCount(), 2);
  } finally {
    await MokksyClient.stopShared();
    if (MOKKSY_URL !== undefined) process.env.MOKKSY_URL = MOKKSY_URL;
  }
});

test("scope rejects a subclass that drops the scope argument", () => {
  // [CLIENT-50, CLIENT-69]
  class UnscopedClient extends MokksyClient {
    constructor(baseUrl: string) { super(baseUrl); }
  }
  assert.throws(() => new UnscopedClient(server.baseUrl).scope(), /forward.*scope/);
});

test("closing a launcher sends EOF to its Mokksy child", { skip: process.platform === "win32" }, async () => {
  // [CLIENT-13, CLIENT-65]
  const directory = await mkdtemp(join(tmpdir(), "mokksy-wrapper-"));
  const launcher = join(directory, "launcher");
  const pidFile = join(directory, "child.pid");
  const quote = (path: string) => `'${path.replaceAll("'", "'\\''")}'`;
  try {
    await writeFile(launcher, `#!/bin/sh\ntrap '' TERM\nexec 3<&0\n${quote(BIN)} "$@" <&3 3<&- &\necho "$!" > ${quote(pidFile)}\nwait "$!"\n`, { mode: 0o700 });
    const wrapped = await MokksyServer.start(launcher);
    const health = await fetch(`${wrapped.baseUrl}/__mokksy/health`);
    await health.body?.cancel();
    assert.equal(health.status, 200);
    await wrapped.close();
    const deadline = Date.now() + 2000;
    while (Date.now() < deadline) {
      try {
        const health = await fetch(`${wrapped.baseUrl}/__mokksy/health`, { signal: AbortSignal.timeout(1000) });
        await health.body?.cancel();
      } catch (error) {
        if (error instanceof TypeError) return;
        throw error;
      }
      await delay(25);
    }
    assert.fail("the wrapped server remained reachable after close()");
  } finally {
    const pid = Number(await readFile(pidFile, "utf8").catch(() => ""));
    if (pid > 0) {
      try { process.kill(pid, "SIGKILL"); } catch (error) {
        if ((error as NodeJS.ErrnoException).code !== "ESRCH") throw error;
      }
    }
    await rm(directory, { recursive: true, force: true });
  }
});

test("close kills a process that ignores SIGTERM", { skip: process.platform === "win32", timeout: 15_000 }, async () => {
  // [CLIENT-11]
  const directory = await mkdtemp(join(tmpdir(), "mokksy-stubborn-"));
  const binary = join(directory, "stubborn");
  try {
    // ignores both SIGTERM and stdin EOF
    await writeFile(binary, "#!/bin/sh\ntrap '' TERM\necho 'MOKKSY_LISTENING http://127.0.0.1:1'\nexec sleep 30\n", { mode: 0o700 });
    const server = await MokksyServer.start(binary);
    const started = performance.now();
    await server.close();
    assert.ok(performance.now() - started >= 4_000, "the process ended before the forced kill");
  } finally {
    await rm(directory, { recursive: true, force: true });
  }
});

test("a subclass gets its own type and binary from every factory", async () => {
  // [CLIENT-69]
  const { MOKKSY_URL } = process.env;
  delete process.env.MOKKSY_URL;
  try {
    const opened = await CustomClient.open();
    try {
      assert.equal(opened.custom(), "custom");
      assert.equal(opened.scope().custom(), "custom");
      assert.equal((await CustomClient.connect(opened.baseUrl)).custom(), "custom");
    } finally {
      await opened.close();
    }
    await assert.rejects(CustomClient.open({ binary: "/no/such/mokksy" }), /ENOENT/);
  } finally {
    if (MOKKSY_URL !== undefined) process.env.MOKKSY_URL = MOKKSY_URL;
  }
});

test("a failed client constructor closes the server opened for it", async (context) => {
  // [CLIENT-12, CLIENT-69]
  const { MOKKSY_URL } = process.env;
  delete process.env.MOKKSY_URL;
  context.after(() => {
    if (MOKKSY_URL !== undefined) process.env.MOKKSY_URL = MOKKSY_URL;
  });
  const close = context.mock.fn();
  const opened: MokksyServer = Object.assign(Object.create(MokksyServer.prototype), { baseUrl: server.baseUrl, close });
  context.mock.method(MokksyServer, "start", async () => opened);
  class FailingClient extends MokksyClient {
    constructor(baseUrl: string, scope?: string) {
      super(baseUrl, scope);
      throw new Error("client initialization failed");
    }
  }
  await assert.rejects(FailingClient.open(), /client initialization failed/);
  assert.equal(close.mock.callCount(), 1);
});

test("each class shares its own server", async () => {
  // [CLIENT-65, CLIENT-69]
  const other = await MokksyServer.start(BIN);
  try {
    const base = await MokksyClient.shared({ url: server.baseUrl });
    const custom = await CustomClient.shared({ url: other.baseUrl });
    assert.equal(custom.custom(), "custom");
    assert.notEqual(custom.baseUrl, base.baseUrl);

    await CustomClient.stopShared();
    assert.equal((await MokksyClient.shared()).baseUrl, base.baseUrl);
  } finally {
    await CustomClient.stopShared();
    await MokksyClient.stopShared();
    await other.close();
  }
});

test("subclass factories prefer the explicit binary and environment over their default", async (context) => {
  // [CLIENT-12, CLIENT-69]
  const start = context.mock.method(MokksyServer, "start", async () =>
    Object.assign(Object.create(MokksyServer.prototype), { baseUrl: server.baseUrl, close() {}, unref() {} }));
  const { MOKKSY_URL, MOKKSY_BIN } = process.env;
  delete process.env.MOKKSY_URL;
  process.env.MOKKSY_BIN = "environment";
  try {
    await (await CustomClient.open({ binary: "explicit" })).close();
    await CustomClient.shared();
    await CustomClient.stopShared();
    delete process.env.MOKKSY_BIN;
    await (await CustomClient.open()).close();
    assert.deepEqual(start.mock.calls.map(({ arguments: args }) => args), [["explicit"], ["environment"], [BIN]]);
  } finally {
    await CustomClient.stopShared();
    if (MOKKSY_URL !== undefined) process.env.MOKKSY_URL = MOKKSY_URL;
    if (MOKKSY_BIN !== undefined) process.env.MOKKSY_BIN = MOKKSY_BIN;
  }
});

test("shared startup reserves the child before subclass code and owns its teardown", async (context) => {
  // [CLIENT-65, CLIENT-69]
  const { MOKKSY_URL, MOKKSY_BIN } = process.env;
  delete process.env.MOKKSY_URL;
  delete process.env.MOKKSY_BIN;
  const close = context.mock.fn();
  const start = context.mock.method(MokksyServer, "start", async () =>
    Object.assign(Object.create(MokksyServer.prototype), { baseUrl: server.baseUrl, close, unref() {} }));
  let nested: Promise<MokksyClient> | undefined;
  class SharedClient extends MokksyClient {
    static override defaultBinary() {
      nested = SharedClient.shared({ binary: "nested" });
      return BIN;
    }
    override close(): never { throw new Error("subclass cleanup failed"); }
  }
  try {
    const client = await SharedClient.shared();
    assert.equal((await nested)?.baseUrl, client.baseUrl);
    assert.equal(start.mock.callCount(), 1);
    await SharedClient.stopShared();
    assert.equal(close.mock.callCount(), 1);
  } finally {
    await SharedClient.stopShared();
    if (MOKKSY_URL !== undefined) process.env.MOKKSY_URL = MOKKSY_URL;
    if (MOKKSY_BIN !== undefined) process.env.MOKKSY_BIN = MOKKSY_BIN;
  }
});

test("gemini stubs by model on v1 routes, with replyError winning", async () => {
  // [CLIENT-27, CLIENT-28, GEMINI-1, CLIENT-23, CLIENT-36]
  const model = `gemini-${crypto.randomUUID()}`;
  const s = mokksy.scope();
  try {
    const text = await s.gemini(model).replyText("ahoy");
    const stream = await s.gemini(model).replyStream(["he", "llo"]);
    await s.gemini(model, "v1beta").replyText("v1beta");
    const body = { contents: [{ role: "user", parts: [{ text: "hi" }] }] };
    const generate = await post(`${s.baseUrl}/v1/models/${model}:generateContent`, body);
    assert.equal(generate.status, 200);
    assert.match(await generate.text(), /ahoy/);
    assert.equal((await post(`${s.baseUrl}/v1/models/${model}:streamGenerateContent?alt=sse`, body)).status, 200);
    assert.equal((await post(`${s.baseUrl}/v1beta/models/${model}:generateContent`, body)).status, 200);
    await text.verify({ times: 1 });
    await stream.verify({ times: 1 });

    await s.gemini(model).replyError(500, "{}");
    assert.equal((await post(`${s.baseUrl}/v1/models/${model}:generateContent`, body)).status, 500);
  } finally {
    await s.reset();
  }
});

class ExtendedGeminiStub extends GeminiStub {
  tier(value: string) { return this.matchEquals("/tier", value); }
}

class ExtendedClient extends MokksyClient {
  override gemini(model: string, apiVersion?: string, vertex?: GeminiVertex): ExtendedGeminiStub {
    return new ExtendedGeminiStub(this, geminiPath(model, apiVersion, vertex), model);
  }
}

test("a client subclass returns its own GeminiStub type on Developer and Vertex routes", async () => {
  // [CLIENT-27, CLIENT-69, GEMINI-1, GEMINI-2]
  const model = `gemini-${crypto.randomUUID()}`;
  const s = new ExtendedClient(mokksy.baseUrl).scope();
  const vertex = { project: "p", location: "l" };
  try {
    // the specialized type survives the fluent calls of the base class; a mistake is a compile error
    const stub: ExtendedGeminiStub = s.gemini(model).temperature(0.5).finishReason("STOP").tier("alpha");
    const developer = await stub.replyText("dev");
    const onVertex = await s.gemini(model, undefined, vertex).tier("alpha").replyText("vtx");
    const beta = await s.gemini(model, "v1beta").replyText("beta");
    const body = { tier: "alpha", generationConfig: { temperature: 0.5 }, contents: [] };
    const reply = await post(`${s.baseUrl}/v1/models/${model}:generateContent`, body);
    assert.equal((await reply.json()).candidates[0].content.parts[0].text, "dev");
    const wrongTier = await post(`${s.baseUrl}/v1/models/${model}:generateContent`, { ...body, tier: "beta" });
    assert.equal(wrongTier.status, 404);
    const wrongTemperature = await post(`${s.baseUrl}/v1/models/${model}:generateContent`, { ...body, generationConfig: { temperature: 0.9 } });
    assert.equal(wrongTemperature.status, 404);
    const path = `${s.baseUrl}/v1beta1/projects/p/locations/l/publishers/google/models/${model}:generateContent`;
    const vertexReply = await post(path, { tier: "alpha" });
    assert.equal((await vertexReply.json()).candidates[0].content.parts[0].text, "vtx");
    assert.equal((await post(`${s.baseUrl}/v1beta/models/${model}:generateContent`, {})).status, 200);
    await developer.verify({ times: 1 });
    await onVertex.verify({ times: 1 });
    await beta.verify({ times: 1 });
  } finally {
    await s.reset();
  }
});

test("closing a client connected to a remote server leaves it running", async () => {
  // [CLIENT-11]
  const remote = await MokksyClient.connect(server.baseUrl);
  await remote.close();
  assert.equal((await fetch(`${server.baseUrl}/__mokksy/health`)).status, 200);
});

test("agentCard serves the card on the well-known path under the prefix", async () => {
  // [CLIENT-25]
  const prefix = `/agent-${crypto.randomUUID()}`;
  await mokksy.agentCard({ name: "Joker" }, prefix);
  const res = await fetch(`${mokksy.baseUrl}${prefix}/.well-known/agent-card.json`);
  assert.deepEqual(await res.json(), { name: "Joker" });
});

test("a stub whose id has URL-reserved and non-ASCII characters can be removed", async () => {
  // [CLIENT-33]
  const id = `a/b ü?#${crypto.randomUUID()}`;
  await mokksy.register({ id, path: "/odd", respond: { kind: "raw", body: "x" } });
  assert.equal(await mokksy.removeStub(id), true);
});

test("reset fails when the server refuses", async () => {
  // [CLIENT-42]
  const refusing = createHttpServer((_, res) => res.writeHead(500).end("no")).listen(0);
  await once(refusing, "listening");
  try {
    const { port } = refusing.address() as AddressInfo;
    await assert.rejects(new MokksyClient(`http://127.0.0.1:${port}`).reset(), /Reset failed: 500/);
  } finally {
    refusing.close();
  }
});

test("dropped unmatched entries fail the unexpected-requests check", async () => {
  // [CLIENT-73, CLIENT-34]
  const fake = createHttpServer((req, res) => {
    const headers = { "content-type": "application/json", "x-mokksy-count": "0", "mokksy-journal-dropped-unmatched": "3" };
    const adding = req.method === "POST";
    res.writeHead(adding ? 201 : 200, headers).end(adding ? '{"id":"s"}' : "[]");
  }).listen(0, "127.0.0.1");
  await once(fake, "listening");
  try {
    const client = await MokksyClient.connect(`http://127.0.0.1:${(fake.address() as AddressInfo).port}`);
    await assert.rejects(client.verifyNoUnexpectedRequests(), /3 unmatched requests were dropped/);
    const stub = await client.register({ path: "/p", respond: { kind: "raw" } });
    await assert.rejects(stub.verify({ times: 1 }), /3 unmatched requests were dropped/);
  } finally {
    fake.closeAllConnections();
    fake.close();
  }
});
