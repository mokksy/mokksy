from base64 import b64encode
from collections.abc import Callable, Mapping
from types import MappingProxyType
from typing import Protocol, Self

from mokksy._errors import MokksyError
from mokksy._events import DEFAULT_AWAIT, Event, EventQuery, MessageEvent, received_query
from mokksy._journal import RecordedRequest
from mokksy._json import JsonValue
from mokksy._reply import NO_DATA, Absent
from mokksy._streams import EndedScript, close_fields
from mokksy._stub import PlainStub, RegisteredStub, Stub, StubAdmin


class WebSocketOpen:
    """What answers once a WebSocket is open."""

    def __init__(self, reply: Callable[[EndedScript, float], RegisteredStub]) -> None:
        self._reply = reply

    def reply(self, script: EndedScript, *, delay: float = 0) -> RegisteredStub:
        """The connection stays open unless the script closes or aborts it; an empty script sends nothing."""
        return self._reply(script, delay)


class WebSocketHandshakeStub(PlainStub):
    """A [WebSocketStub] with a handshake header: a message has no handshake to answer, so no `on_message`."""

    _reply_headers: Mapping[str, str] = MappingProxyType({})

    def __init__(self, admin: StubAdmin, path: str) -> None:
        super().__init__(admin, path, "GET")

    def on_open(self) -> WebSocketOpen:
        """What to play once the connection is open."""

        def reply(script: EndedScript, delay: float) -> RegisteredStub:
            return self._answer("websocket", {"open": script.steps()}, delay=delay, chunk_delay=script.chunk_delay)

        return WebSocketOpen(reply)

    def reply_header(self, name: str, value: str) -> "WebSocketHandshakeStub":
        """Adds a header to the handshake response, such as the subprotocol the client asked for."""
        return self._copy(_reply_headers={**self._reply_headers, name: value})

    def _reply_fields(self, fields: Mapping[str, JsonValue]) -> Mapping[str, JsonValue]:
        own = fields.get("headers")
        headers: dict[str, JsonValue] = {**self._reply_headers, **(own if isinstance(own, dict) else {})}
        return {**fields, "headers": headers} if headers else fields


class WebSocketStub(WebSocketHandshakeStub):
    """A WebSocket endpoint: the matchers select the handshake, `reply_error` refuses it. Messaging is experimental in
    1.0.

    ```python
    mokksy.web_socket("/realtime").on_open().reply(StreamScript().send({"type": "session.created"}))
    mokksy.web_socket("/realtime").on_message().body("/type", "ping").reply(StreamScript().send({"type": "pong"}))
    ```
    """

    def on_message(self) -> "WebSocketMessageStub":
        """Answers the messages of connections whose handshake meets the matchers set so far; then match the message."""
        if self._reply_headers:  # `reply_header` keeps the class, so the type checker is not the only guard
            raise TypeError("a message has no handshake to answer: use reply_header with on_open or reply_error")
        return self._copy_as(WebSocketMessageStub)


class WebSocketMessageStub(Stub):
    """Answers WebSocket messages, from `web_socket(path).on_message()`: the matchers see the handshake's path and
    headers, with the message as body. Experimental in 1.0.
    """

    def reply(self, script: EndedScript, *, delay: float = 0) -> RegisteredStub:
        return self._answer("websocketMessage", {"steps": script.steps()}, delay=delay, chunk_delay=script.chunk_delay)


class WebSocketAdmin(Protocol):
    def stream_command(
        self,
        id: str,
        action: str,
        data: JsonValue | Absent = NO_DATA,
        event: str | None = None,
        *,
        fields: Mapping[str, JsonValue] | None = None,
    ) -> None:
        """Sends a command to the open connection `id`."""
        raise NotImplementedError

    def await_event[E: Event](self, query: EventQuery[E], timeout: float = DEFAULT_AWAIT) -> E:
        """The first event that meets the query."""
        raise NotImplementedError


class WebSocketConnection:
    """One open WebSocket of the server, returned by `await_web_socket`. Every method acts on this connection only and
    raises [MokksyError] when the server rejects it, such as after it closed.

    ```python
    connection = mokksy.await_web_socket("/realtime", 5)
    connection.await_message().body("/type")
    connection.send({"type": "done"}).close(1000, "bye")
    ```
    """

    def __init__(self, admin: WebSocketAdmin, id: str) -> None:
        self._admin = admin
        self._id = id
        self._last_message = 0

    @property
    def id(self) -> str:
        return self._id

    def send(self, data: JsonValue) -> Self:
        """Sends a text frame; anything but a string goes as compact JSON."""
        self._admin.stream_command(self._id, "send", data)
        return self

    def send_bytes(self, data: bytes) -> Self:
        """Sends a binary frame."""
        self._admin.stream_command(self._id, "send", fields={"dataBase64": b64encode(data).decode("ascii")})
        return self

    def close(self, code: int | None = None, reason: str | None = None) -> None:
        """Sends a close frame, with an optional code and reason."""
        self._admin.stream_command(self._id, "close", fields=close_fields(code, reason))

    def abort(self) -> None:
        """Drops the connection without a close frame."""
        self._admin.stream_command(self._id, "abort")

    def await_message(self, timeout: float = DEFAULT_AWAIT) -> RecordedRequest:
        """Returns the next message with the handshake metadata, sharing the cursor with `await_message_event`."""
        message = self.await_message_event(timeout).handshake
        if message is None:
            raise MokksyError(f"The server returned a message without a WebSocket handshake for {self.id}")
        return message

    def await_message_event(self, timeout: float = DEFAULT_AWAIT) -> MessageEvent:
        """The next message the client sent on this connection that this method has not returned yet, waiting up to
        `timeout` seconds for it.
        Make one call at a time on a connection: overlapping calls return the same message.

        Read a binary one with `body_bytes()`. Messages the journal dropped to keep within its limits are skipped.
        Raises `AssertionError` listing the latest events when the timeout passes.
        """
        event = self._admin.await_event(received_query(self._id, self._last_message), timeout)
        self._last_message = event.seq
        return event
