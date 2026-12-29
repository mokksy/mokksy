import re
from base64 import b64decode
from collections.abc import Mapping, Sequence
from dataclasses import dataclass, field
from typing import Self

from mokksy._admin_models import (
    ChunkEvent,
    ClosestStub,
    ConnectionEvent,
    EventBase,
    MessageEvent,
    RequestEvent,
    ResponseEvent,
    WebhookReplyEvent,
)
from mokksy._admin_wire import from_wire as _from_wire
from mokksy._json import JsonValue

_BAD_ESCAPE = re.compile(r"~(?![01])")
_ARRAY_INDEX = re.compile(r"0|[1-9][0-9]*")
_MODELS: dict[str, type[EventBase]] = {
    "request": RequestEvent,
    "webhook": RequestEvent,
    "webhookReply": WebhookReplyEvent,
    "received": MessageEvent,
    "sent": MessageEvent,
    "open": ConnectionEvent,
    "close": ConnectionEvent,
    "response": ResponseEvent,
    "chunk": ChunkEvent,
}


def event_from_wire(wire: Mapping[str, object]) -> EventBase:
    """The journal entry as the generated model of its `type`; an unknown type reads as a request."""
    model = _MODELS.get(str(wire.get("type")))
    if model is None:
        # why a body is missing may be a value a request cannot have
        return _from_wire(RequestEvent, {key: value for key, value in wire.items() if key != "bodyDropped"})
    return _from_wire(model, wire)


@dataclass(frozen=True)
class RecordedRequest:
    """A request in the server's journal."""

    method: str
    path: str
    headers: dict[str, str]
    query: str | None
    scope: str | None
    matched_stub: str | None
    closest_stub: ClosestStub | None
    timestamp_ms: int
    _body: JsonValue = field(default=None, repr=False)
    _body_text: str | None = field(default=None, repr=False)
    _body_base64: str | None = field(default=None, repr=False)
    binary: bool | None = None
    """Whether a WebSocket message was a binary frame rather than a text one; `None` for anything else."""

    @classmethod
    def from_wire(cls, wire: Mapping[str, object]) -> Self:
        e = event_from_wire(wire)
        return cls(
            method=e.method,
            path=e.path,
            headers=e.headers,
            query=e.query,
            scope=e.scope,
            matched_stub=e.matched_stub,
            closest_stub=e.closest_stub if isinstance(e, RequestEvent | MessageEvent) else None,
            timestamp_ms=e.timestamp_ms,
            _body=e.body,
            _body_text=e.body_text,
            _body_base64=e.body_base64,
            binary=e.binary if isinstance(e, MessageEvent) else None,
        )

    def body_bytes(self) -> bytes:
        """The body exactly as received, also a binary WebSocket message; empty without a body."""
        if self._body_base64 is not None:
            return b64decode(self._body_base64)
        return (self._body_text or "").encode()

    def body(self, pointer: str | None = None) -> JsonValue:
        """The parsed body, or the value at an RFC 6901 JSON pointer, `None` if absent.

        Raises `ValueError` for a nonempty pointer without a leading slash.
        """
        if not pointer:
            return self._body
        if not pointer.startswith("/"):
            raise ValueError(f"Not a JSON pointer: {pointer!r}")
        value = self._body
        for token in pointer[1:].split("/"):
            if _BAD_ESCAPE.search(token):
                return None
            key = token.replace("~1", "/").replace("~0", "~")
            if isinstance(value, list):
                if not _ARRAY_INDEX.fullmatch(key) or int(key) >= len(value):
                    return None
                value = value[int(key)]
            elif isinstance(value, dict) and key in value:
                value = value[key]
            else:
                return None
        return value


def _excerpt(text: str) -> str:
    return text if len(text) <= 200 else f"{text[:200]}…"


def describe_misses(requests: Sequence[RecordedRequest]) -> str:
    """One `METHOD path` line per request, each followed by the conditions its closest stub failed."""
    lines: list[str] = []
    for r in requests:
        # a message is told apart by its text, not by the handshake's method and path
        message = "" if r.binary is None else f" {_excerpt(r.body_bytes().decode(errors='replace'))}"
        lines.append(f"  {r.method} {r.path}{f'?{r.query}' if r.query else ''}{message}")
        lines.extend(f"    - {f}" for f in (r.closest_stub.failed if r.closest_stub else []))
    return "\n".join(lines)
