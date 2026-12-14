from collections.abc import Sequence
from typing import Self

from mokksy._json import JsonValue
from mokksy._stub import JsonRpcStub, RegisteredStub, StubAdmin


class A2AStub(JsonRpcStub):
    """A2A 1.0.0 (https://a2a-protocol.org/latest/specification/): JSON-RPC replies and HTTP+JSON stream events."""

    def __init__(self, admin: StubAdmin, path: str) -> None:
        super().__init__(admin, path)
        self._id: dict[str, JsonValue] = {}

    def response_id(self, id: str | int) -> Self:
        """Pins the response `id`; by default the request id is echoed."""
        self._id = {"id": id}
        return self

    def reply_result(self, result: JsonValue) -> RegisteredStub:
        return self._reply("a2a.result", {"result": result, **self._id})

    def reply_rpc_error(self, code: int, message: str) -> RegisteredStub:
        return self._reply("a2a.error", {"code": code, "message": message, **self._id})

    def reply_events(self, events: Sequence[JsonValue]) -> RegisteredStub:
        """Streams one JSON-RPC result per SSE event."""
        return self._reply("a2a.stream", {"events": [*events], **self._id})

    def reply_events_then_error(self, events: Sequence[JsonValue], code: int, message: str) -> RegisteredStub:
        """Streams the events, then a JSON-RPC error that ends the stream."""
        error: dict[str, JsonValue] = {"code": code, "message": message}
        return self._reply("a2a.stream", {"events": [*events], "error": error, **self._id})

    def reply_bare_events(self, events: Sequence[JsonValue]) -> RegisteredStub:
        """Streams unwrapped events for the HTTP+JSON binding."""
        return self._reply("a2a.stream", {"events": [*events], "bare": True})
