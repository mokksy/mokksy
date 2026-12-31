from collections.abc import Sequence
from typing import Self

from mokksy._json import JsonValue
from mokksy._reply import given, items_of, require_int
from mokksy._stub import PlainStub, RegisteredStub


class A2AStub(PlainStub):
    """A2A 1.0.0 (https://a2a-protocol.org/latest/specification/): JSON-RPC replies and HTTP+JSON stream events.

    `response_id` pins the response `id`; by default the request id is echoed.
    """

    def method(self, name: str) -> Self:
        return self._only("/method", name)

    def reply_result(
        self, result: JsonValue, *, response_id: str | int | None = None, delay: float = 0
    ) -> RegisteredStub:
        return self._answer("a2a.result", {"result": result, **given(id=response_id)}, delay=delay)

    def reply_rpc_error(
        self, code: int, message: str, *, response_id: str | int | None = None, delay: float = 0
    ) -> RegisteredStub:
        require_int(code, "code")
        return self._answer("a2a.error", {"code": code, "message": message, **given(id=response_id)}, delay=delay)

    def reply_events(
        self,
        events: Sequence[JsonValue],
        *,
        response_id: str | int | None = None,
        delay: float = 0,
        chunk_delay: float = 0,
    ) -> RegisteredStub:
        """Streams one JSON-RPC result per SSE event."""
        fields = {"events": items_of(events, "events"), **given(id=response_id)}
        return self._answer("a2a.stream", fields, delay=delay, chunk_delay=chunk_delay)

    def reply_events_then_error(
        self,
        events: Sequence[JsonValue],
        code: int,
        message: str,
        *,
        response_id: str | int | None = None,
        delay: float = 0,
        chunk_delay: float = 0,
    ) -> RegisteredStub:
        """Streams the events, then a JSON-RPC error that ends the stream."""
        require_int(code, "code")
        error: dict[str, JsonValue] = {"code": code, "message": message}
        fields: dict[str, JsonValue] = {"events": items_of(events, "events"), "error": error, **given(id=response_id)}
        return self._answer("a2a.stream", fields, delay=delay, chunk_delay=chunk_delay)

    def reply_bare_events(
        self, events: Sequence[JsonValue], *, delay: float = 0, chunk_delay: float = 0
    ) -> RegisteredStub:
        """Streams unwrapped events for the HTTP+JSON binding."""
        return self._answer(
            "a2a.stream", {"events": items_of(events, "events"), "bare": True}, delay=delay, chunk_delay=chunk_delay
        )
