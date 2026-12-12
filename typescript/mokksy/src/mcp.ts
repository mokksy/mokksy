import { Stub } from "./stub.ts";

/** MCP: match a JSON-RPC method and params, supply the `result`. */
export class McpStub extends Stub {
  method(v: string) { return this.matchEquals("/method", v); }
  toolName(v: string) { return this.matchEquals("/params/name", v); }
  promptName(v: string) { return this.matchEquals("/params/name", v); }
  resourceUri(v: string) { return this.matchEquals("/params/uri", v); }

  replyResult(result: unknown) { return this.reply("mcp.result", { result }); }
  replyResultAsSse(result: unknown) { return this.reply("mcp.result.sse", { result }); }
  replyToolText(text: string) { return this.replyResult({ content: [{ type: "text", text }], isError: false }); }
  replyRpcError(code: number, message: string) { return this.reply("mcp.error", { code, message }); }
}
