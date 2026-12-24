import { after, test } from "node:test";
import { MokksyClient, MokksyServer } from "@mokksy/mokksy";

const server = await MokksyServer.start();
const mokksy = new MokksyClient(server.baseUrl);
after(() => server.close());

test("A2A", async () => {
  // [SRV-88, CLIENT-20]
// snips-start: ts_a2a_message
await mokksy.a2a().method("SendMessage").replyResult({ task: { id: "t1" } });
// snips-end: ts_a2a_message

// snips-start: ts_a2a_card
await mokksy.agentCard({ name: "Test agent" });
// snips-end: ts_a2a_card

// snips-start: ts_a2a_errors
await mokksy.a2a().method("GetTask").replyRpcError(-32001, "Task not found");
// snips-end: ts_a2a_errors

// snips-start: ts_a2a_stream
await mokksy.a2a()
  .method("SendStreamingMessage")
  .delayBetweenChunks(50)
  .replyEvents([{ statusUpdate: { taskId: "t1" } }]);
// snips-end: ts_a2a_stream
});

test("MCP", async () => {
  // [CLIENT-20]
// snips-start: ts_mcp_stubs
await mokksy.mcp().method("tools/call").toolName("weather").replyToolText("Sunny");
await mokksy.mcp().method("tools/list").replyResult({ tools: [] });
await mokksy.mcp().method("resources/read").resourceUri("file:///x")
  .replyRpcError(-32002, "Resource not found");
// snips-end: ts_mcp_stubs
});
