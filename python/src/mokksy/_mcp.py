from typing import Self

from mokksy._json import JsonValue
from mokksy._reply import require_int
from mokksy._stub import PlainStub, RegisteredStub


class McpStub(PlainStub):
    """MCP: match a JSON-RPC method and params, supply the `result`. The request `id` is echoed."""

    def method(self, name: str) -> Self:
        """The JSON-RPC method, such as `tools/call`."""
        return self._only("/method", name)

    def tool_name(self, name: str) -> Self:
        return self._only("/params/name", name)

    def prompt_name(self, name: str) -> Self:
        return self._only("/params/name", name)

    def resource_uri(self, uri: str) -> Self:
        return self._only("/params/uri", uri)

    def reply_result(self, result: JsonValue, *, delay: float = 0) -> RegisteredStub:
        return self._answer("mcp.result", {"result": result}, delay=delay)

    def reply_result_as_sse(self, result: JsonValue, *, delay: float = 0) -> RegisteredStub:
        return self._answer("mcp.result.sse", {"result": result}, delay=delay)

    def reply_tool_text(self, text: str, *, delay: float = 0) -> RegisteredStub:
        return self.reply_result({"content": [{"type": "text", "text": text}], "isError": False}, delay=delay)

    def reply_rpc_error(self, code: int, message: str, *, delay: float = 0) -> RegisteredStub:
        require_int(code, "code")
        return self._answer("mcp.error", {"code": code, "message": message}, delay=delay)
