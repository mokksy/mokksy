import { after, before, test } from "node:test";
import assert from "node:assert/strict";
import { once } from "node:events";
import { request } from "node:http";
import { createServer, type AddressInfo } from "node:net";
import { MokksyClient, MokksyServer } from "../src/index.ts";

let server: MokksyServer;
let mokksy: MokksyClient;
const BIN = process.env.MOKKSY_BIN ?? new URL("../../../rust/target/debug/mokksy", import.meta.url).pathname;

before(async () => {
  server = await MokksyServer.start(BIN);
  mokksy = new MokksyClient(server.baseUrl);
});
after(() => server.close());

const chat = (baseUrl: string, model: string, user: string) =>
  fetch(`${baseUrl}/v1/chat/completions`, {
    method: "POST",
    headers: { "content-type": "application/json" },
    body: JSON.stringify({ model, messages: [{ role: "user", content: user }] }),
  });

test("once stubs serve a single request, then 404 is journaled", async () => {
  const model = `gpt-${crypto.randomUUID()}`;
  const s = mokksy.scope();
  try {
    await s.openaiChat().model(model).once().replyText("only once");
    assert.equal((await chat(s.baseUrl, model, "1")).status, 200);
    assert.equal((await chat(s.baseUrl, model, "2")).status, 404);
    const unmatched = await s.unmatchedRequests();
    assert.ok(unmatched.some((r: any) => r.body.model === model));
    await s.reset();
    await s.verifyNoUnexpectedRequests();
  } finally {
    await s.reset();
  }
});

test("removeStub and unknown kind", async () => {
  const model = `gpt-${crypto.randomUUID()}`;
  const id = await mokksy.openaiChat().model(model).replyText("x");
  assert.equal(await mokksy.removeStub(id), true);
  assert.equal(await mokksy.removeStub(id), false);
  await assert.rejects(mokksy.register({ path: "/x", respond: { kind: "nope" } }), /unknown respond.kind/);
});

test("a header named __proto__ is required like any other header", async () => {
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

test("echoes a string JSON-RPC id [SRV-88]", async () => {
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
  const path = `/remote-${crypto.randomUUID()}`;
  const remote = await MokksyClient.connect(`${mokksy.baseUrl}/`);
  await remote.register({ method: "GET", path, respond: { kind: "raw", body: "hi" } });
  assert.equal(await (await fetch(`${mokksy.baseUrl}${path}`)).text(), "hi");
});

test("connecting to nothing fails", async () => {
  // a port that was just free; fetch refuses low ports like 1 without even trying
  const server = createServer().listen(0);
  await once(server, "listening");
  const { port } = server.address() as AddressInfo;
  server.close();
  await assert.rejects(MokksyClient.connect(`http://127.0.0.1:${port}`), (e: Error) =>
    /Cannot reach mokksy/.test(e.message) && /ECONNREFUSED/.test(String((e.cause as Error).cause)));
});

test("unmatched stubs are reported", async () => {
  using own = await MokksyServer.start(BIN);
  const isolated = new MokksyClient(own.baseUrl);
  await isolated.register({ path: "/ping", respond: { kind: "raw" } });
  await assert.rejects(isolated.verifyNoUnmatchedStubs(), /ping/);

  await fetch(`${isolated.baseUrl}/ping`);
  await isolated.verifyNoUnmatchedStubs();
});
