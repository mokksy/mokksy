from typing import Self

from mokksy._json import JsonValue
from mokksy._stub import JsonRpcStub, RegisteredStub


class McpStub(JsonRpcStub):
    """MCP: match a JSON-RPC method and params, supply the `result`. The request `id` is echoed."""

    def tool_name(self, name: str) -> Self:
        return self.match_equals("/params/name", name)

    def prompt_name(self, name: str) -> Self:
        return self.match_equals("/params/name", name)

    def resource_uri(self, uri: str) -> Self:
        return self.match_equals("/params/uri", uri)

    def reply_result(self, result: JsonValue) -> RegisteredStub:
        return self._reply("mcp.result", {"result": result})

    def reply_result_as_sse(self, result: JsonValue) -> RegisteredStub:
        return self._reply("mcp.result.sse", {"result": result})

    def reply_tool_text(self, text: str) -> RegisteredStub:
        return self.reply_result({"content": [{"type": "text", "text": text}], "isError": False})

    def reply_rpc_error(self, code: int, message: str) -> RegisteredStub:
        return self._reply("mcp.error", {"code": code, "message": message})
