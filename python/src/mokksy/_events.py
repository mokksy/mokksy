import copy
import json
import time
from collections.abc import Callable, Mapping, Sequence
from dataclasses import dataclass, replace
from typing import Protocol, Self

import httpx

from mokksy._admin_models import JournalEntry
from mokksy._admin_wire import from_wire as _from_wire
from mokksy._errors import MokksyError
from mokksy._journal import RecordedRequest
from mokksy._json import JsonValue

DEFAULT_AWAIT = 5.0
"""How long, in seconds, a waiting check without an explicit timeout waits."""


@dataclass(frozen=True)
class Event:
    """One entry of the server's journal."""

    seq: int
    """Position in the journal; grows in the order events are recorded."""
    type: str
    """What happened; `request` for a received request.

    A WebSocket `sent` is recorded once the write succeeds, so a client may get the message just before the
    event is visible, and the `received` event of its answer may come first: await `sent`, do not query once.
    """
    request: RecordedRequest

    @property
    def binary(self) -> bool | None:
        """As `RecordedRequest.binary`."""
        return self.request.binary

    @classmethod
    def from_wire(cls, wire: Mapping[str, object]) -> Self:
        e = _from_wire(JournalEntry, wire)
        if e.seq is None or e.type is None:
            raise MokksyError("The server sent an event without seq or type")
        return cls(seq=e.seq, type=e.type, request=RecordedRequest.from_wire(wire))

    def __str__(self) -> str:
        r = self.request
        return f"#{self.seq} {self.type} {r.method} {r.path}{f'?{r.query}' if r.query else ''}"


class _HasId(Protocol):
    @property
    def id(self) -> str: ...


@dataclass(frozen=True)
class EventQuery:
    """Which events of the journal to look at; every condition must hold. Queries are immutable.

    Create one with [any] or [request].

    ```python
    paid = EventQuery.request("/payments").match_equals("/status", "paid")
    mokksy.await_event(paid)
    ```
    """

    _type: str | None = None
    _path: str | None = None
    _stub: str | None = None
    _stream: str | None = None
    _after: int = 0
    _match: tuple[dict[str, JsonValue], ...] = ()
    _conditions: tuple[Callable[[Event], bool], ...] = ()

    @classmethod
    def any(cls) -> Self:
        """Every event."""
        return cls()

    @classmethod
    def request(cls, path: str) -> Self:
        """Requests on exactly this path, without the scope prefix."""
        return cls(_type="request", _path=path)

    def stub(self, stub: _HasId) -> Self:
        """Only events served by this stub."""
        return replace(self, _stub=stub.id)

    def after(self, event: Event) -> Self:
        """Only events recorded after this one."""
        return replace(self, _after=event.seq)

    def match_equals(self, path: str, value: JsonValue) -> Self:
        """Requires the body value at `path`, a JSON pointer as on a stub, to equal `value`; rejects `None`."""
        if value is None:
            raise ValueError("match_equals cannot match JSON null: the server reads `equals: null` as absent")
        return self._matching({"path": path, "equals": copy.deepcopy(value)})  # the caller may change it later

    def match_contains(self, path: str, text: str) -> Self:
        """Requires the (stringified) body value at `path` to contain `text`."""
        return self._matching({"path": path, "contains": text})

    def match_near(self, path: str, value: float) -> Self:
        """Requires the body number at `path` to be within 1e-6 of `value`."""
        return self._matching({"path": path, "near": value})

    def where(self, condition: Callable[[Event], bool]) -> Self:
        """Requires the event to pass `condition`, for what the matchers cannot express.

        It runs in the test process, so the server sends every event that meets the other conditions.

        ```python
        EventQuery.request("/payments").where(lambda e: "idempotency-key" in e.request.headers)
        ```
        """
        return replace(self, _conditions=(*self._conditions, condition))

    @property
    def after_seq(self) -> int:
        """The `seq` given to [after], else 0."""
        return self._after

    def to_wire(self, after: int, limit: int) -> dict[str, JsonValue]:
        """The request body of the query endpoint; `limit` 0 means no limit."""
        body: dict[str, JsonValue] = {"afterSeq": after}
        # the server cannot apply a condition, so it must not cut the result short
        if limit > 0 and not self._conditions:
            body["limit"] = limit
        if self._type is not None:
            body["type"] = self._type
        if self._path is not None:
            body["path"] = self._path
        if self._stub is not None:
            body["stub"] = self._stub
        if self._stream is not None:
            body["stream"] = self._stream
        if self._match:
            body["match"] = [*copy.deepcopy(self._match)]
        return body

    def filter(self, events: Sequence[Event]) -> list[Event]:
        """The events that pass every [where] condition."""
        return [e for e in events if all(condition(e) for condition in self._conditions)]

    def __str__(self) -> str:
        if self._stream is not None:
            text = f"message received on {self._stream}"
        else:
            text = "any event" if self._path is None else f"request {self._path}"
        if self._stub is not None:
            text += f" served by {self._stub}"
        if self._after:
            text += f" after #{self._after}"
        if self._match:
            text += " matching " + ", ".join(json.dumps(m) for m in self._match)
        if self._conditions:
            text += " with a custom condition"
        return text

    def _matching(self, matcher: dict[str, JsonValue]) -> Self:
        return replace(self, _match=(*self._match, matcher))


def received_query(stream: str, after: int) -> EventQuery:
    """Messages received on the WebSocket `stream`, after the event `after`."""
    return EventQuery(_type="received", _stream=stream, _after=after)


def event_lines(events: Sequence[Event]) -> str:
    return "".join(f"\n  {event}" for event in events)


def within[T](remaining: float, request: Callable[[float], T]) -> T:
    """Runs one request of a wait, giving it what is left of the wait plus a second to get the last answer.

    A server that does not answer in time fails the check.
    """
    try:
        # clamped: huge values overflow
        return request(min(max(remaining + 1.0, 0.001), 3600))
    except MokksyError as e:
        if isinstance(e.__cause__, httpx.TimeoutException):
            raise AssertionError("The server did not answer in time") from e  # noqa: TRY004 - a failed check
        raise


def pause(deadline: float) -> None:
    """Pauses between two requests of a wait, never past its deadline."""
    time.sleep(min(0.02, max(0.0, deadline - time.monotonic())))
