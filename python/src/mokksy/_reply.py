"""The values replies are made of, and the checks the types cannot make."""

import json
import math
from collections.abc import Mapping, Sequence
from dataclasses import dataclass
from decimal import Decimal
from enum import Enum
from typing import cast

from mokksy._duration import require_duration
from mokksy._json import JsonValue


class Absent(Enum):
    """An argument that was not passed; `None` is a value, sent as JSON `null`."""

    DATA = 0


NO_DATA = Absent.DATA


@dataclass(frozen=True)
class ToolCall:
    """A tool call of a reply; missing `arguments` are `{}`, a missing `id` is decided by the server."""

    name: str
    arguments: Mapping[str, JsonValue] | None = None
    id: str | None = None


type ToolCalls = ToolCall | tuple[ToolCall, *tuple[ToolCall, ...]]
"""One tool call or a non-empty tuple of them."""


def given(**fields: JsonValue) -> dict[str, JsonValue]:
    """`fields` without the ones left at `None`."""
    return {name: value for name, value in fields.items() if value is not None}


def many[T](value: T | tuple[T, ...] | None, single: type, name: str) -> list[T] | None:
    if value is None:
        return None
    items = [cast("T", value)] if isinstance(value, single) else list(cast("tuple[T, ...]", value))
    if not items:
        raise ValueError(f"{name} needs at least one value")
    return items


def tool_calls_of(tool_call: ToolCalls | None) -> list[JsonValue] | None:
    calls = many(tool_call, ToolCall, "tool_call")
    if calls is None:
        return None
    return [given(name=c.name, arguments=dict(c.arguments or {}), id=c.id) for c in calls]


def require_content(**content: object) -> None:
    if all(value is None for value in content.values()):
        raise ValueError(f"an empty reply: give at least one of {', '.join(content)}")


def require_int(value: int, name: str) -> None:
    if isinstance(value, bool) or not isinstance(value, int):  # pyright: ignore[reportUnnecessaryIsInstance]
        raise TypeError(f"{name} must be an integer, got {value!r}")


def require_number(value: float, name: str) -> None:
    if isinstance(value, bool) or not isinstance(value, int | float):  # pyright: ignore[reportUnnecessaryIsInstance]
        raise TypeError(f"{name} must be a number, got {value!r}")


def items_of[T](values: Sequence[T], name: str) -> list[T]:
    """`values` as a list; a string is a sequence too, but of characters."""
    if isinstance(values, str | bytes):
        raise TypeError(f"{name} must be a list, not a string: {values!r}")
    return [*values]


def vectors_of(vectors: Sequence[Sequence[float]]) -> list[JsonValue]:
    """Embedding vectors as lists of numbers."""
    rows: list[JsonValue] = []
    for vector in vectors:
        row = items_of(vector, "embedding")
        for x in row:
            require_number(x, "embedding value")
        rows.append([*row])
    return rows


def require_count(value: int, name: str) -> None:
    require_int(value, name)
    if value < 0:
        raise ValueError(f"{name} must be non-negative, got {value}")


def require_status(status: int, low: int = 200) -> None:
    if isinstance(status, bool) or not isinstance(status, int):  # pyright: ignore[reportUnnecessaryIsInstance]
        raise TypeError(f"status must be an integer, got {status!r}")
    if not low <= status <= 599:
        raise ValueError(f"status must be {low}-599, got {status}")


def retry_after_headers(retry_after: float | None) -> dict[str, JsonValue] | None:
    """The `retry-after` header, in whole seconds rounded up."""
    if retry_after is None:
        return None
    require_duration(retry_after)  # rejects what is not a duration
    return {"retry-after": str(math.ceil(Decimal(str(retry_after))))}


def json_body(value: object) -> JsonValue:
    """A `raw` reply body: objects and arrays as they are; the server sends a string as it is, so scalars as text."""
    text = json.dumps(value, allow_nan=False)
    return json.loads(text) if isinstance(value, Mapping | list | tuple) else text
