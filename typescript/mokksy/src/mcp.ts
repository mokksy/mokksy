import { PlainStub } from "./http.ts";
import type { ReplyOptions } from "./reply.ts";

/** MCP: match a JSON-RPC method and params, supply the `result`. */
export class McpStub extends PlainStub {
  /** The JSON-RPC method, such as `tools/call`. */
  method(v: string) { return this.body("/method", v); }
  toolName(v: string) { return this.body("/params/name", v); }
  promptName(v: string) { return this.body("/params/name", v); }
  resourceUri(v: string) { return this.body("/params/uri", v); }

  replyResult(result: unknown, options?: ReplyOptions) { return this.answer("mcp.result", { ...options, result }); }
  replyResultAsSse(result: unknown, options?: ReplyOptions) { return this.answer("mcp.result.sse", { ...options, result }); }
  replyToolText(text: string, options?: ReplyOptions) {
    return this.replyResult({ content: [{ type: "text", text }], isError: false }, options);
  }
  replyRpcError(code: number, message: string, options?: ReplyOptions) {
    return this.answer("mcp.error", { ...options, code, message });
  }
}
