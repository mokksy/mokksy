import { test } from "node:test";
import assert from "node:assert/strict";
import { Client } from "@modelcontextprotocol/sdk/client/index.js";
import { StreamableHTTPClientTransport } from "@modelcontextprotocol/sdk/client/streamableHttp.js";
import { LATEST_PROTOCOL_VERSION } from "@modelcontextprotocol/sdk/types.js";
import { mokksy } from "./mokksy.ts";


test("the official MCP client calls a tool", async () => {
  // the handshake is stubbed like any other call
  await mokksy.mcp().method("initialize").replyResult({
    protocolVersion: LATEST_PROTOCOL_VERSION,
    capabilities: { tools: {} },
    serverInfo: { name: "mokksy", version: "1.0.0" },
  });
  await mokksy.mcp().method("notifications/initialized").replyError(202, "");
  // no server-initiated stream
  await mokksy.register({ method: "GET", path: "/mcp", respond: { kind: "raw", status: 405 } });
  await mokksy.mcp().method("tools/call").toolName("weather").replyToolText("Sunny");

  const client = new Client({ name: "test", version: "1.0.0" });
  await client.connect(new StreamableHTTPClientTransport(new URL(`${mokksy.baseUrl}/mcp`)));
  const result = await client.callTool({ name: "weather", arguments: {} });
  await client.close();

  assert.deepEqual(result.content, [{ type: "text", text: "Sunny" }]);
});
