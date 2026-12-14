import re
from collections.abc import Mapping, Sequence
from dataclasses import dataclass, field
from typing import Any, Self

from mokksy._json import JsonValue

_BAD_ESCAPE = re.compile(r"~(?![01])")
_ARRAY_INDEX = re.compile(r"0|[1-9][0-9]*")


@dataclass(frozen=True)
class ClosestStub:
    """The stub that came closest to an unmatched request, and the conditions it failed."""

    id: str
    name: str | None
    failed: list[str]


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
    received_at_ms: int
    _body: JsonValue = field(default=None, repr=False)

    @classmethod
    def from_wire(cls, wire: Mapping[str, Any]) -> Self:
        closest = wire.get("closestStub")
        return cls(
            method=wire["method"],
            path=wire["path"],
            headers=dict(wire["headers"]),
            query=wire.get("query"),
            scope=wire.get("scope"),
            matched_stub=wire.get("matchedStub"),
            closest_stub=ClosestStub(id=closest["id"], name=closest.get("name"), failed=list(closest["failed"]))
            if closest is not None
            else None,
            received_at_ms=wire["receivedAtMs"],
            _body=wire["body"],
        )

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


def describe_misses(requests: Sequence[RecordedRequest]) -> str:
    """One `METHOD path` line per request, each followed by the conditions its closest stub failed."""
    lines: list[str] = []
    for r in requests:
        lines.append(f"  {r.method} {r.path}{f'?{r.query}' if r.query else ''}")
        lines.extend(f"    - {f}" for f in (r.closest_stub.failed if r.closest_stub else []))
    return "\n".join(lines)
