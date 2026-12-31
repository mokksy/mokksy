// snips-start: ts_mcp_sdk
import assert from "node:assert/strict";
import { Client } from "@modelcontextprotocol/sdk/client/index.js";
import { StreamableHTTPClientTransport } from "@modelcontextprotocol/sdk/client/streamableHttp.js";
import { LATEST_PROTOCOL_VERSION } from "@modelcontextprotocol/sdk/types.js";
import { MokksyClient, MokksyServer } from "@mokksy/mokksy";

const server = await MokksyServer.start();
const mokksy = new MokksyClient(server.baseUrl);
const path = "/mcp";

await mokksy.mcp(path).method("initialize").replyResult({
  protocolVersion: LATEST_PROTOCOL_VERSION,
  capabilities: { tools: {} },
  serverInfo: { name: "test-server", version: "1.0.0" },
});
await mokksy.mcp(path).method("notifications/initialized").replyError(202, "");
await mokksy.register({ method: "GET", path, respond: { kind: "raw", status: 405 } });
await mokksy.mcp(path).method("tools/call").toolName("weather").replyToolText("Sunny");

const client = new Client({ name: "test-client", version: "1.0.0" });
try {
  await client.connect(new StreamableHTTPClientTransport(new URL(`${mokksy.baseUrl}${path}`)));
  const result = await client.callTool({ name: "weather", arguments: {} });
  assert.deepEqual(result.content, [{ type: "text", text: "Sunny" }]);
  await mokksy.verifyNoUnexpectedRequests();
} finally {
  await client.close();
}
await server.close();
// snips-end: ts_mcp_sdk
