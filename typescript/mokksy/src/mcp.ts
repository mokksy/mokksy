import { PlainStub } from "./http.ts";
import { requireInteger, type ReplyOptions } from "./reply.ts";

/** MCP: match a JSON-RPC method and params, supply the `result`. */
export class McpStub extends PlainStub {
  /** The JSON-RPC method, such as `tools/call`. */
  method(v: string) { return this.only("/method", v); }
  toolName(v: string) { return this.only("/params/name", v); }
  promptName(v: string) { return this.only("/params/name", v); }
  resourceUri(v: string) { return this.only("/params/uri", v); }

  replyResult(result: unknown, options?: ReplyOptions) { return this.answer("mcp.result", { ...options, result }); }
  replyResultAsSse(result: unknown, options?: ReplyOptions) { return this.answer("mcp.result.sse", { ...options, result }); }
  replyToolText(text: string, options?: ReplyOptions) {
    return this.replyResult({ content: [{ type: "text", text }], isError: false }, options);
  }
  async replyRpcError(code: number, message: string, options?: ReplyOptions) {
    requireInteger(code, "code");
    return this.answer("mcp.error", { ...options, code, message });
  }
}
