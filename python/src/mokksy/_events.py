import copy
import json
import time
from collections.abc import Callable, Mapping, Sequence
from dataclasses import dataclass, field, replace
from types import SimpleNamespace
from typing import Protocol, Self

import httpx

from mokksy._errors import MokksyError
from mokksy._journal import RecordedRequest, event_from_wire
from mokksy._json import JsonValue

DEFAULT_AWAIT = 5.0
"""How long, in seconds, a waiting check without an explicit timeout waits."""


@dataclass(frozen=True)
class Event:
    """One entry of the server's journal.

    A typed query, such as `EventQuery.response()`, returns the matching subclass. An attribute that does not apply to
    an event is `None`; a type this client does not know is a plain `Event`.

    ```python
    response = mokksy.await_event(EventQuery.response().path("/payments"))
    assert response.status == 201
    ```
    """

    seq: int
    """Position in the journal; grows in the order events are recorded."""
    type: str
    """What happened: `request`, `response`, `chunk`, `open`, `received`, `sent`, `close`, `webhook` or `webhookReply`.

    A WebSocket `sent` is recorded once the write succeeds, so a client may get the message just before the
    event is visible, and the `received` event of its answer may come first: await `sent`, do not query once.
    """
    exchange: int
    """The `seq` of the `request` or `webhook` that began the exchange; WebSocket events carry that of the handshake."""
    stream: str | None
    """Id of the WebSocket or streamed reply."""
    status: int | None
    """The status of a `response` or `webhookReply`."""
    error: str | None
    """Why a webhook got no status."""
    code: int | None
    reason: str | None
    """The close code and reason of a `close`."""
    aborted: bool | None
    """On a `close`, whether the connection or stream ended without completing."""
    event_name: str | None
    """The SSE event name of a `chunk`."""
    body_dropped: str | None
    """Why a body was not kept: `notRecorded` or `tooLarge`."""
    _data: RecordedRequest = field(repr=False)

    @property
    def method(self) -> str:
        """The method of the request that the event belongs to."""
        return self._data.method

    @property
    def path(self) -> str:
        """The path of the request that the event belongs to, without the scope prefix."""
        return self._data.path

    @property
    def scope(self) -> str | None:
        return self._data.scope

    @property
    def matched_stub(self) -> str | None:
        """Id of the stub that served or sent it; `None` if none did."""
        return self._data.matched_stub

    @property
    def timestamp_ms(self) -> int:
        return self._data.timestamp_ms

    @property
    def request(self) -> RecordedRequest | None:
        """The request of a `request`, `webhook` or `webhookReply`."""
        return None

    @property
    def binary(self) -> bool | None:
        """As `RecordedRequest.binary`."""
        return self._data.binary

    def body(self, pointer: str | None = None) -> JsonValue:
        """The body of the request, message, reply or chunk, as `RecordedRequest.body`."""
        return self._data.body(pointer)

    def body_bytes(self) -> bytes:
        """As `RecordedRequest.body_bytes`."""
        return self._data.body_bytes()

    @staticmethod
    def from_wire(wire: Mapping[str, object]) -> "Event":
        kind = wire.get("type")
        if not isinstance(kind, str):
            raise MokksyError("The server sent an event without a type")
        e = event_from_wire(wire)
        # an unknown type reads as a request, which would lose the fields of its own
        own = e if kind in _EVENT_CLASSES else SimpleNamespace(**wire)
        dropped = wire.get("bodyDropped")
        return _EVENT_CLASSES.get(kind, Event)(
            seq=e.seq,
            type=kind,
            exchange=e.exchange,
            stream=getattr(own, "stream", None),
            status=getattr(own, "status", None),
            error=getattr(own, "error", None),
            code=getattr(own, "code", None),
            reason=getattr(own, "reason", None),
            aborted=getattr(own, "aborted", None),
            event_name=getattr(own, "event", None),
            body_dropped=None if dropped is None else str(dropped),
            _data=RecordedRequest.from_wire(wire),
        )

    def __str__(self) -> str:
        r = self._data
        status = "" if self.status is None else f" {self.status}"
        stream = f" stream={self.stream}" if self.stream is not None else ""
        return (
            f"#{self.seq} {self.type} {r.method} {r.path}{f'?{r.query}' if r.query else ''}{status}"
            f" exchange=#{self.exchange}{stream}"
        )


class RequestEvent(Event):
    """A `request` the server received, or a `webhook` it is about to send."""

    @property
    def request(self) -> RecordedRequest:
        return self._data


class ResponseEvent(Event):
    """A `response`: the reply handed to the HTTP library, which does not prove the client got it.

    Its body is kept only if the stub or server records responses.
    """

    status: int  # pyright: ignore[reportIncompatibleVariableOverride]


class WebhookReplyEvent(Event):
    """A `webhookReply`: what a webhook got back, with `status` or `error`."""

    @property
    def request(self) -> RecordedRequest:
        """The webhook as it was sent."""
        return self._data


class MessageEvent(Event):
    """A WebSocket message, `received` or `sent`, or a `chunk` of a streamed reply."""

    @property
    def handshake(self) -> RecordedRequest | None:
        """The headers and query of the WebSocket handshake; `None` for a `chunk`."""
        return None if self.type == "chunk" else self._data


class ConnectionEvent(Event):
    """A WebSocket `open` or `close`, or the `close` of a streamed reply."""

    @property
    def handshake(self) -> RecordedRequest | None:
        """The headers and query of the WebSocket handshake; `None` for the end of a streamed reply."""
        return self._data if self._data.headers else None


_EVENT_CLASSES: dict[str, type[Event]] = {
    "request": RequestEvent,
    "webhook": RequestEvent,
    "response": ResponseEvent,
    "webhookReply": WebhookReplyEvent,
    "received": MessageEvent,
    "sent": MessageEvent,
    "chunk": MessageEvent,
    "open": ConnectionEvent,
    "close": ConnectionEvent,
}


class _HasId(Protocol):
    @property
    def id(self) -> str: ...


@dataclass(frozen=True)
class EventQuery[E: Event]:
    """Which events of the journal to look at; every condition must hold. Queries are immutable.

    `E` is the class of the events the query returns. Create one with `any`, `request`, `response` or another factory.

    ```python
    paid = EventQuery.request("/payments").match_equals("/status", "paid")
    mokksy.await_event(paid)
    ```
    """

    _event_class: type[E]
    _type: str | None = None
    _path: str | None = None
    _stub: str | None = None
    _stream: str | None = None
    _exchange: int | None = None
    _status: int | None = None
    _after: int = 0
    _match: tuple[dict[str, JsonValue], ...] = ()
    _conditions: tuple[Callable[[E], bool], ...] = ()

    @staticmethod
    def any() -> "EventQuery[Event]":
        """Every event."""
        return EventQuery(Event)

    @staticmethod
    def request(path: str) -> "EventQuery[RequestEvent]":
        """Requests on exactly this path, without the scope prefix."""
        return EventQuery(RequestEvent, "request", path)

    @staticmethod
    def response() -> "EventQuery[ResponseEvent]":
        """Replies of the server."""
        return EventQuery(ResponseEvent, "response")

    @staticmethod
    def message_received() -> "EventQuery[MessageEvent]":
        """WebSocket messages from the client."""
        return EventQuery(MessageEvent, "received")

    @staticmethod
    def message_sent() -> "EventQuery[MessageEvent]":
        """WebSocket messages from the server."""
        return EventQuery(MessageEvent, "sent")

    @staticmethod
    def stream_chunk() -> "EventQuery[MessageEvent]":
        """Frames of streamed replies; recorded only when the stub or server records responses."""
        return EventQuery(MessageEvent, "chunk")

    @staticmethod
    def connection_opened() -> "EventQuery[ConnectionEvent]":
        """Opened WebSockets."""
        return EventQuery(ConnectionEvent, "open")

    @staticmethod
    def connection_closed() -> "EventQuery[ConnectionEvent]":
        """Closed WebSockets and ended streamed replies."""
        return EventQuery(ConnectionEvent, "close")

    @staticmethod
    def webhook() -> "EventQuery[RequestEvent]":
        """Webhooks the server sends."""
        return EventQuery(RequestEvent, "webhook")

    @staticmethod
    def webhook_reply() -> "EventQuery[WebhookReplyEvent]":
        """What webhooks got back."""
        return EventQuery(WebhookReplyEvent, "webhookReply")

    def path(self, path: str) -> Self:
        """Only events on exactly this path, without the scope prefix."""
        return replace(self, _path=path)

    def stub(self, stub: _HasId) -> Self:
        """Only events served or sent by this stub."""
        return replace(self, _stub=stub.id)

    def stream(self, stream_id: str) -> Self:
        """Only events of the WebSocket or streamed reply with this id."""
        return replace(self, _stream=stream_id)

    def exchange(self, event: Event) -> Self:
        """Only events of the same exchange as this one, such as the response to a request."""
        return replace(self, _exchange=event.exchange)

    def status(self, status: int) -> Self:
        """Only replies with this status; for `response` and `webhook_reply`."""
        return replace(self, _status=status)

    def after(self, event: Event) -> Self:
        """Only events recorded after this one."""
        return self.after_position(event.seq)

    def after_position(self, seq: int) -> Self:
        """Only events whose `seq` is greater than `seq`."""
        return replace(self, _after=seq)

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

    def where(self, condition: Callable[[E], bool]) -> Self:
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
        if self._exchange is not None:
            body["exchange"] = self._exchange
        if self._status is not None:
            body["status"] = self._status
        if self._match:
            body["match"] = [*copy.deepcopy(self._match)]
        return body

    def filter(self, events: Sequence[Event]) -> list[E]:
        """The events that pass every [where] condition; the server has already filtered by type."""
        typed = [e for e in events if isinstance(e, self._event_class)]
        return [e for e in typed if all(condition(e) for condition in self._conditions)]

    def __str__(self) -> str:
        text = self._type or "any event"
        if self._path is not None:
            text += f" {self._path}"
        if self._stream is not None:
            text += f" on {self._stream}"
        if self._exchange is not None:
            text += f" of exchange #{self._exchange}"
        if self._status is not None:
            text += f" with status {self._status}"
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


def received_query(stream: str, after: int) -> EventQuery[MessageEvent]:
    """Messages received on the WebSocket `stream`, after the event `after`."""
    return EventQuery.message_received().stream(stream).after_position(after)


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
