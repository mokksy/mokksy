import type { MokksyScope } from "@mokksy/mokksy";
import type { TestContext } from "node:test";
import assert from "node:assert/strict";
import { Client } from "@modelcontextprotocol/sdk/client/index.js";
import { StreamableHTTPClientTransport, StreamableHTTPError } from "@modelcontextprotocol/sdk/client/streamableHttp.js";
import { ErrorCode, LATEST_PROTOCOL_VERSION, McpError, ToolListChangedNotificationSchema } from "@modelcontextprotocol/sdk/types.js";
import { test } from "./mokksy.ts";

// Stubs are immutable on a shared server, so each test uses its own path and handshake.
async function connect(mokksy: MokksyScope, t: TestContext) {
  const path = `/mcp-${crypto.randomUUID()}`;
  await mokksy.mcp(path).method("initialize").replyResult({
    protocolVersion: LATEST_PROTOCOL_VERSION,
    capabilities: { tools: {}, resources: {}, prompts: {} },
    serverInfo: { name: "mokksy", version: "1.2.3" },
  });
  // a notification has no id: acknowledge with 202 Accepted
  await mokksy.post(path).body("/method", "notifications/initialized").replyStatus(202);
  // SDK may open a GET SSE stream; 405 = none
  await mokksy.register({ method: "GET", path, reply: { kind: "raw", status: 405 } });
  const client = new Client({ name: "test", version: "1.0.0" });
  t.after(() => client.close());
  await client.connect(new StreamableHTTPClientTransport(new URL(`${mokksy.baseUrl}${path}`)), { timeout: 5_000 });
  return { client, mcp: () => mokksy.mcp(path), path };
}

test("the handshake reports the stubbed server info and capabilities", async (mokksy, t) => {
  // [SRV-88, CLIENT-20]
  const { client } = await connect(mokksy, t);
  assert.deepEqual(client.getServerVersion(), { name: "mokksy", version: "1.2.3" });
  assert.deepEqual(client.getServerCapabilities(), { tools: {}, resources: {}, prompts: {} });
});

test("the official SDK receives a notification on its open GET stream", async (mokksy, t) => {
  // [CLIENT-61, CLIENT-63]
  const path = `/mcp-live-${crypto.randomUUID()}`;
  await mokksy.mcp(path).method("initialize").replyResult({
    protocolVersion: LATEST_PROTOCOL_VERSION,
    capabilities: { tools: { listChanged: true }, resources: {}, prompts: {} },
    serverInfo: { name: "mokksy", version: "1.2.3" },
  });
  await mokksy.post(path).body("/method", "notifications/initialized").replyStatus(202);
  const events = await mokksy.sse(path).header("accept", "text/event-stream").replyLive(); // the GET only, not POSTs
  const client = new Client({ name: "test", version: "1.0.0" });
  t.after(() => client.close());
  const changed = new Promise((resolve) => client.setNotificationHandler(ToolListChangedNotificationSchema, resolve));
  await client.connect(new StreamableHTTPClientTransport(new URL(`${mokksy.baseUrl}${path}`)), { timeout: 5_000 });
  const live = await events.awaitConnection(2_000);
  await live.send({ jsonrpc: "2.0", method: "notifications/tools/list_changed" });
  let timer: NodeJS.Timeout | undefined;
  const deadline = new Promise((_, reject) => { timer = setTimeout(() => reject(new Error("no notification within 2s")), 2_000); });
  t.after(() => clearTimeout(timer));
  assert.deepEqual(await Promise.race([changed, deadline]), { method: "notifications/tools/list_changed" });
  await live.close();
});

test("structured tool output is validated against its outputSchema", async (mokksy, t) => {
  // [SRV-88, CLIENT-20]
  const { client, mcp } = await connect(mokksy, t);
  const outputSchema = { type: "object", properties: { temp: { type: "number" } }, required: ["temp"] };
  const inputSchema = { type: "object" };
  await mcp().method("tools/list").replyResult({
    tools: [{ name: "good", inputSchema, outputSchema }, { name: "bad", inputSchema, outputSchema }],
  });
  await mcp().method("tools/call").toolName("good").replyResult({ content: [], structuredContent: { temp: 21 } });
  await mcp().method("tools/call").toolName("bad").replyResult({ content: [], structuredContent: { temp: "warm" } });

  const { tools } = await client.listTools();
  const good = await client.callTool({ name: "good" });

  assert.deepEqual(tools[0].outputSchema, outputSchema);
  assert.deepEqual(good.structuredContent, { temp: 21 });
  await assert.rejects(
    client.callTool({ name: "bad" }),
    (e) => e instanceof McpError && e.code === ErrorCode.InvalidParams,
  );
});

test("calls a tool by name", async (mokksy, t) => {
  // [SRV-88, CLIENT-20]
  const { client, mcp } = await connect(mokksy, t);
  await mcp().method("tools/call").toolName("weather").replyToolText("Sunny");

  const result = await client.callTool({ name: "weather", arguments: {} });

  assert.deepEqual(result.content, [{ type: "text", text: "Sunny" }]);
  assert.equal(result.isError, false);
});

test("a tool error result is returned, not thrown", async (mokksy, t) => {
  // [SRV-88, CLIENT-20]
  const { client, mcp } = await connect(mokksy, t);
  await mcp().method("tools/call").toolName("flaky").replyResult({ content: [{ type: "text", text: "boom" }], isError: true });

  const result = await client.callTool({ name: "flaky", arguments: {} });

  assert.equal(result.isError, true);
  assert.deepEqual(result.content, [{ type: "text", text: "boom" }]);
});

test("lists and reads resources by uri", async (mokksy, t) => {
  // [SRV-88, CLIENT-20]
  const { client, mcp } = await connect(mokksy, t);
  await mcp().method("resources/list").replyResult({ resources: [{ uri: "file:///a.txt", name: "a" }] });
  await mcp().method("resources/read").resourceUri("file:///a.txt")
    .replyResult({ contents: [{ uri: "file:///a.txt", mimeType: "text/plain", text: "hello" }] });

  const { resources } = await client.listResources();
  const { contents } = await client.readResource({ uri: "file:///a.txt" });

  assert.deepEqual(resources, [{ uri: "file:///a.txt", name: "a" }]);
  assert.deepEqual(contents, [{ uri: "file:///a.txt", mimeType: "text/plain", text: "hello" }]);
});

test("lists and gets prompts by name", async (mokksy, t) => {
  // [SRV-88, CLIENT-20]
  const { client, mcp } = await connect(mokksy, t);
  await mcp().method("prompts/list").replyResult({ prompts: [{ name: "greet" }] });
  await mcp().method("prompts/get").promptName("greet")
    .replyResult({ messages: [{ role: "user", content: { type: "text", text: "Say hi" } }] });

  const { prompts } = await client.listPrompts();
  const { messages } = await client.getPrompt({ name: "greet" });

  assert.deepEqual(prompts, [{ name: "greet" }]);
  assert.deepEqual(messages, [{ role: "user", content: { type: "text", text: "Say hi" } }]);
});

test("a result delivered as an SSE message event is parsed", async (mokksy, t) => {
  // [SRV-88, CLIENT-20]
  const { client, mcp } = await connect(mokksy, t);
  await mcp().method("tools/call").toolName("stream").replyResultAsSse({ content: [{ type: "text", text: "via sse" }] });

  // the SDK matches the response to its request by id, so a result proves the id was echoed
  const result = await client.callTool({ name: "stream", arguments: {} });

  assert.deepEqual(result.content, [{ type: "text", text: "via sse" }]);
});

test("a JSON-RPC error becomes McpError with its code", async (mokksy, t) => {
  // [SRV-88, CLIENT-20]
  const { client, mcp } = await connect(mokksy, t);
  await mcp().method("tools/call").toolName("bad").replyRpcError(-32602, "Invalid params");

  await assert.rejects(
    client.callTool({ name: "bad", arguments: {} }),
    (e) => e instanceof McpError && e.code === ErrorCode.InvalidParams && e.message.includes("Invalid params"),
  );
});

test("ping resolves with an empty result", async (mokksy, t) => {
  // [SRV-88, CLIENT-20]
  const { client, mcp } = await connect(mokksy, t);
  await mcp().method("ping").replyResult({});

  assert.deepEqual(await client.ping(), {});
});

test("an HTTP 500 rejects the call with StreamableHTTPError", async (mokksy, t) => {
  // [SRV-88, CLIENT-20]
  const { client, mcp } = await connect(mokksy, t);
  await mcp().method("tools/call").toolName("down").replyError(500, { message: "upstream down" });

  await assert.rejects(
    client.callTool({ name: "down", arguments: {} }),
    (e) => e instanceof StreamableHTTPError && e.code === 500,
  );
});

test("a reply slower than the request timeout rejects with RequestTimeout", async (mokksy, t) => {
  // [SRV-70, CLIENT-20]
  const { client, mcp, path } = await connect(mokksy, t);
  await mcp().method("tools/call").toolName("slow").replyToolText("late", { delayMs: 500 });
  // on timeout the SDK sends a notification/cancelled
  await mokksy.post(path).body("/method", "notifications/cancelled").replyStatus(202);

  await assert.rejects(
    client.callTool({ name: "slow", arguments: {} }, undefined, { timeout: 50 }),
    (e) => e instanceof McpError && e.code === ErrorCode.RequestTimeout,
  );
});
