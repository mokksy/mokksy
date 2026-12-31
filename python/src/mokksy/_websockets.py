from base64 import b64encode
from collections.abc import Mapping
from typing import NoReturn, Protocol, Self

from mokksy._errors import MokksyError
from mokksy._events import DEFAULT_AWAIT, Event, EventQuery, MessageEvent, received_query
from mokksy._journal import RecordedRequest
from mokksy._json import JsonValue
from mokksy._streams import NO_DATA, Absent, StreamScript, close_fields
from mokksy._stub import RegisteredStub, Stub, StubAdmin


class WebSocketStub(Stub):
    """A WebSocket endpoint: the matchers select the handshake, `reply_error` refuses it.

    ```python
    mokksy.web_socket("/realtime").on_open(StreamScript().chunk({"type": "session.created"})).reply_web_socket()
    ```
    """

    def __init__(self, admin: StubAdmin, path: str) -> None:
        super().__init__(admin, "GET", path)
        self._open: list[JsonValue] = []
        self._reply_headers: dict[str, str] = {}

    def on_open(self, script: StreamScript) -> Self:
        """What to play once the connection is open; it then stays open unless the script closes or aborts it."""
        return self._copy(_open=script.steps())

    def reply_header(self, name: str, value: str) -> Self:
        """Adds a header to the handshake response, such as the subprotocol the client asked for."""
        return self._copy(_reply_headers={**self._reply_headers, name: value})

    def reply_web_socket(self) -> RegisteredStub:
        return self._reply("websocket", {"open": self._open})

    def _reply(
        self,
        kind: str,
        fields: Mapping[str, JsonValue],
        extra_match: list[JsonValue] | None = None,
        priority: int = 0,
        path_suffix: str = "",
    ) -> RegisteredStub:
        if self._reply_headers:
            fields = {**fields, "headers": dict(self._reply_headers)}
        return super()._reply(kind, fields, extra_match, priority, path_suffix)


class WebSocketMessageStub(Stub):
    """Answers WebSocket messages: the matchers see the handshake's path and headers, with the message as body.

    ```python
    mokksy.web_socket_message("/realtime").match_equals("/type", "ping").reply_messages(StreamScript().chunk("pong"))
    ```
    """

    def __init__(self, admin: StubAdmin, path: str) -> None:
        super().__init__(admin, "GET", path)

    def reply_messages(self, script: StreamScript) -> RegisteredStub:
        return self._reply("websocketMessage", {"steps": script.steps()})

    def reply_error(self, status: int, body: str, content_type: str = "application/json") -> NoReturn:
        """A message has no HTTP response: script a `close` with a code instead. Always raises."""
        raise NotImplementedError("A WebSocket message has no HTTP response; script a close instead")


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
        self._admin.stream_command(self._id, "chunk", data)
        return self

    def send_bytes(self, data: bytes) -> Self:
        """Sends a binary frame."""
        self._admin.stream_command(self._id, "chunk", fields={"dataBase64": b64encode(data).decode("ascii")})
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
