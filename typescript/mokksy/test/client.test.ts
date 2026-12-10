import { after, before, test } from "node:test";
import assert from "node:assert/strict";
import { once } from "node:events";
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

const chat = (model: string, user: string, extra: object = {}) =>
  fetch(`${mokksy.baseUrl}/v1/chat/completions`, {
    method: "POST",
    headers: { "content-type": "application/json" },
    body: JSON.stringify({ model, messages: [{ role: "user", content: user }], ...extra }),
  });

test("sync chat completion with delay", async () => {
  const model = `gpt-${crypto.randomUUID()}`;
  await mokksy.openaiChat().model(model).userMessageContains("hello").delay(100).replyText("Hi there");
  const t0 = Date.now();
  const body = await (await chat(model, "say hello")).json() as any;
  assert.ok(Date.now() - t0 >= 100);
  assert.equal(body.model, model);
  assert.equal(body.choices[0].message.content, "Hi there");
});

test("streams SSE chunks and [DONE]", async () => {
  const model = `gpt-${crypto.randomUUID()}`;
  await mokksy.openaiChat().model(model).delayBetweenChunks(5).replyStream(["a", "b", "c"]);
  const res = await chat(model, "stream", { stream: true });
  assert.match(res.headers.get("content-type")!, /text\/event-stream/);
  const events = (await res.text()).split("\n\n").filter(Boolean).map((e) => e.replace(/^data: /, ""));
  assert.equal(events.at(-1), "[DONE]");
  const text = events.slice(0, -1).map((e) => JSON.parse(e).choices[0]?.delta?.content ?? "").join("");
  assert.equal(text, "abc");
});

test("anthropic messages stream has named events", async () => {
  const model = `claude-${crypto.randomUUID()}`;
  await mokksy.anthropicMessages().model(model).replyStream(["x", "y"]);
  const res = await fetch(`${mokksy.baseUrl}/v1/messages`, {
    method: "POST", headers: { "content-type": "application/json" },
    body: JSON.stringify({ model, max_tokens: 5, stream: true, messages: [{ role: "user", content: "hi" }] }),
  });
  const body = await res.text();
  for (const e of ["message_start", "content_block_delta", "message_stop"]) assert.match(body, new RegExp(`event: ${e}`));
});

test("once stubs serve a single request, then 404 is journaled", async () => {
  const model = `gpt-${crypto.randomUUID()}`;
  await mokksy.openaiChat().model(model).once().replyText("only once");
  assert.equal((await chat(model, "1")).status, 200);
  assert.equal((await chat(model, "2")).status, 404);
  const unmatched = await mokksy.unmatchedRequests();
  assert.ok(unmatched.some((r: any) => r.body.model === model));
  await mokksy.reset();
  await mokksy.verifyNoUnexpectedRequests();
});

test("removeStub and unknown kind", async () => {
  const model = `gpt-${crypto.randomUUID()}`;
  const id = await mokksy.openaiChat().model(model).replyText("x");
  assert.equal(await mokksy.removeStub(id), true);
  assert.equal(await mokksy.removeStub(id), false);
  await assert.rejects(mokksy.register({ path: "/x", respond: { kind: "nope" } }), /unknown respond.kind/);
});

test("mcp stubs match method and tool name, echo id, support SSE and errors", async () => {
  const path = `/mcp-${crypto.randomUUID()}`;
  await mokksy.mcp(path).method("tools/call").toolName("weather").replyToolText("Sunny");
  await mokksy.mcp(path).method("resources/read").resourceUri("file:///x").replyRpcError(-32002, "Resource not found");
  await mokksy.mcp(path).method("prompts/get").replyResultAsSse({ messages: [] });
  const rpc = (id: number, method: string, params: object) =>
    fetch(mokksy.baseUrl + path, {
      method: "POST",
      headers: { "content-type": "application/json" },
      body: JSON.stringify({ jsonrpc: "2.0", id, method, params }),
    });

  const call = await (await rpc(9, "tools/call", { name: "weather" })).json() as any;
  assert.deepEqual(call, { jsonrpc: "2.0", id: 9, result: { content: [{ type: "text", text: "Sunny" }], isError: false } });
  const err = await (await rpc("abc", "resources/read", { uri: "file:///x" })).json() as any;
  assert.equal(err.id, "abc");
  assert.equal(err.error.code, -32002);
  const sse = await rpc(3, "prompts/get", {});
  assert.match(sse.headers.get("content-type")!, /text\/event-stream/);
  assert.match(await sse.text(), /^event: message\ndata: \{.*"id":3/);
  await mokksy.verifyNoUnexpectedRequests();
});

const rpc = (path: string, method: string, params: object) =>
  fetch(`${mokksy.baseUrl}${path}`, {
    method: "POST",
    headers: { "content-type": "application/json" },
    body: JSON.stringify({ jsonrpc: "2.0", id: 7, method, params }),
  });

test("a2a SendMessage returns a task and echoes the request id", async () => {
  const path = `/a2a-${crypto.randomUUID()}`;
  const task = { id: "t1", contextId: "c1", status: { state: "TASK_STATE_COMPLETED" } };
  await mokksy.a2a(path).method("SendMessage").replyResult({ task });
  const body = await (await rpc(path, "SendMessage", { message: { messageId: "m", role: "ROLE_USER", parts: [{ text: "hi" }] } })).json() as any;
  assert.equal(body.id, 7);
  assert.deepEqual(body.result.task, task);
});

test("a2a error and streaming events", async () => {
  const path = `/a2a-${crypto.randomUUID()}`;
  await mokksy.a2a(path).method("GetTask").replyRpcError(-32001, "Task not found");
  const err = await (await rpc(path, "GetTask", { id: "x" })).json() as any;
  assert.equal(err.error.code, -32001);

  const status = (state: string) => ({ statusUpdate: { taskId: "t", contextId: "c", status: { state } } });
  await mokksy.a2a(path).method("SendStreamingMessage").delayBetweenChunks(5)
    .replyEvents([status("TASK_STATE_WORKING"), status("TASK_STATE_COMPLETED")]);
  const text = await (await rpc(path, "SendStreamingMessage", {})).text();
  const states = text.split("\n\n").filter(Boolean).map((e) => JSON.parse(e.replace(/^data: /, "")).result.statusUpdate.status.state);
  assert.deepEqual(states, ["TASK_STATE_WORKING", "TASK_STATE_COMPLETED"]);
});

test("a2a agent card is served under a prefix", async () => {
  const prefix = `/a2a-${crypto.randomUUID()}`;
  const card = {
    name: "Joker", description: "jokes", version: "1.0.0",
    supportedInterfaces: [{ url: mokksy.baseUrl + prefix, protocolBinding: "JSONRPC", protocolVersion: "1.0" }],
    capabilities: { streaming: true }, defaultInputModes: ["text/plain"], defaultOutputModes: ["text/plain"], skills: [],
  };
  await mokksy.agentCard(card, prefix);
  const got = await (await fetch(`${mokksy.baseUrl}${prefix}/.well-known/agent-card.json`)).json();
  assert.deepEqual(got, card);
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
