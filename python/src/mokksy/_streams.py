import copy
from base64 import b64encode
from collections.abc import Mapping
from enum import StrEnum
from typing import Literal, Self

from mokksy._duration import to_ms
from mokksy._json import JsonValue
from mokksy._reply import NO_DATA, Absent, given, require_int
from mokksy._stub import LiveStub, PlainStub, RegisteredStub, StubAdmin


class Framing(StrEnum):
    """How the chunks of a `stream` go on the wire: one NDJSON line per chunk, or the bytes as they are."""

    NDJSON = "ndjson"
    RAW = "raw"


class _Script:
    """The steps of a script and the pause between them; every change returns a new script."""

    def __init__(self, *, chunk_delay: float = 0) -> None:
        to_ms(chunk_delay)
        self._chunk_delay = chunk_delay
        self._steps: tuple[dict[str, JsonValue], ...] = ()

    @property
    def chunk_delay(self) -> float:
        """The pause between two steps, in seconds."""
        return self._chunk_delay

    def steps(self) -> list[JsonValue]:
        return [copy.deepcopy(step) for step in self._steps]

    def _step(self, step: dict[str, JsonValue], delay: float, **fields: JsonValue) -> Self:
        if (delay_ms := to_ms(delay)) > 0:
            step["delayMs"] = delay_ms
        script = copy.copy(self)
        script._steps = (*self._steps, step | given(**fields))
        return script

    def _end[S: _Script](self, kind: type[S], step: dict[str, JsonValue], delay: float) -> S:
        ended = kind(chunk_delay=self._chunk_delay)
        ended._steps = self._step(step, delay)._steps
        return ended


class EndedScript(_Script):
    """A script after `close` or `abort`: ready to reply with, with no further steps."""


class StreamScript(EndedScript):
    """Messages, errors and how it ends, each step after its own delay in seconds. Immutable: every step returns a new
    script.

    ```python
    StreamScript().send("hello").send({"n": 1}, delay=0.1).error("boom").abort(delay=0.2)
    ```

    A string is sent as is, any other JSON value as compact JSON.

    On a WebSocket `send` is a text frame, `send_bytes` a binary one, `close` sends the close frame and `error` and
    `send_raw` are rejected.
    """

    def send(self, data: JsonValue, *, delay: float = 0) -> Self:
        """Sends `data` in the framing of the stream."""
        return self._step({"action": "send", "data": copy.deepcopy(data)}, delay)

    def send_bytes(self, data: bytes, *, delay: float = 0) -> Self:
        """Sends `data` as it is; a binary frame on a WebSocket."""
        return self._step({"action": "send", **_payload(data)}, delay)

    def send_raw(self, data: str | bytes, *, delay: float = 0) -> Self:
        """Writes `data` without the framing, to break the protocol. A WebSocket rejects it."""
        return self._step({"action": "raw", **_payload(data)}, delay)

    def error(self, message: str, *, delay: float = 0) -> Self:
        """Sends an error message and keeps streaming."""
        return self._step({"action": "error", "data": message}, delay)

    def close(self, code: int | None = None, reason: str | None = None, *, delay: float = 0) -> EndedScript:
        """Closes a WebSocket, with an optional code and reason. HTTP streams reject it."""
        return self._end(EndedScript, {"action": "close", **close_fields(code, reason)}, delay)

    def abort(self, *, delay: float = 0) -> EndedScript:
        """Drops the connection mid-body."""
        return self._end(EndedScript, {"action": "abort"}, delay)


class EndedSseScript(_Script):
    """An SSE script after `abort`: ready to reply with, with no further steps."""


class SseScript(EndedSseScript):
    """Scripted server-sent events: events, comments, errors and raw bytes, each step after its own delay in seconds.
    Immutable: every step returns a new script.

    `event` is the `event:` name, `id` the `id:` field (an empty one resets the client's last event ID) and `retry`
    how many seconds the client waits before it reconnects.

    ```python
    (SseScript()
        .comment("keep-alive")
        .send({"text": "Hel"}, event="delta", id="1")
        .send_raw('data: {"cut off')  # broken on purpose
        .abort())
    ```
    """

    def send(
        self,
        data: JsonValue,
        *,
        delay: float = 0,
        event: str | None = None,
        id: str | None = None,
        retry: float | None = None,
    ) -> Self:
        """Sends one event; a string is its data as is, any other JSON value goes as compact JSON."""
        step: dict[str, JsonValue] = {"action": "send", "data": copy.deepcopy(data)}
        return self._step(step, delay, **_sse_fields(event, id, retry))

    def send_bytes(
        self,
        data: bytes,
        *,
        delay: float = 0,
        event: str | None = None,
        id: str | None = None,
        retry: float | None = None,
    ) -> Self:
        """Sends an event whose data is these bytes."""
        return self._step({"action": "send", **_payload(data)}, delay, **_sse_fields(event, id, retry))

    def send_raw(self, data: str | bytes, *, delay: float = 0) -> Self:
        """Writes `data` as it is, outside any event, to break the protocol."""
        return self._step({"action": "raw", **_payload(data)}, delay)

    def comment(self, text: str, *, delay: float = 0) -> Self:
        """Writes `text` as comment lines, such as a keep-alive."""
        return self._step({"action": "comment", "data": text}, delay)

    def error(
        self,
        message: str,
        *,
        delay: float = 0,
        event: str | None = None,
        id: str | None = None,
        retry: float | None = None,
    ) -> Self:
        """Sends an `error` event and keeps streaming."""
        return self._step({"action": "error", "data": message}, delay, **_sse_fields(event, id, retry))

    def abort(self, *, delay: float = 0) -> EndedSseScript:
        """Drops the connection mid-body."""
        return self._end(EndedSseScript, {"action": "abort"}, delay)


def _payload(data: str | bytes) -> dict[str, JsonValue]:
    """The payload of a step or command: text as it is, bytes as base64."""
    if isinstance(data, str):
        return {"data": data}
    return {"dataBase64": b64encode(data).decode("ascii")}


def _sse_fields(event: str | None, id: str | None, retry: float | None) -> dict[str, JsonValue]:
    """The fields of one server-sent event that were given."""
    return given(event=event, id=id, retryMs=None if retry is None else to_ms(retry))


def close_fields(code: int | None, reason: str | None) -> dict[str, JsonValue]:
    """The fields of a `close` step or command that were given."""
    fields: dict[str, JsonValue] = {}
    if code is not None:
        require_int(code, "code")
        fields["code"] = code
    if reason is not None:
        fields["reason"] = reason
    return fields


class LiveStream:
    """A connection held open by a live stub; each call raises [MokksyError] unless the server delivers it."""

    def __init__(self, admin: StubAdmin, id: str) -> None:
        self._admin = admin
        self._id = id

    @property
    def id(self) -> str:
        return self._id

    def send(self, data: JsonValue) -> Self:
        """Sends a frame; a string is sent as is, anything else as compact JSON."""
        return self._command("send", data)

    def send_raw(self, data: str | bytes) -> Self:
        """Writes `data` without the framing, to break the protocol."""
        return self._command("raw", fields=_payload(data))

    def error(self, message: str) -> Self:
        """Sends an error message (an SSE `error` event on SSE) and keeps the stream open."""
        return self._command("error", message)

    def close(self) -> None:
        """Ends the body cleanly."""
        self._command("close")

    def abort(self) -> None:
        """Drops the connection mid-body."""
        self._command("abort")

    def _command(
        self, action: str, data: JsonValue | Absent = NO_DATA, fields: Mapping[str, JsonValue] | None = None
    ) -> Self:
        self._admin.stream_command(self._id, action, data, fields=fields)
        return self


class LiveSse(LiveStream):
    """An open SSE connection: a [LiveStream] that also takes event fields and comments."""

    def send(
        self, data: JsonValue, *, event: str | None = None, id: str | None = None, retry: float | None = None
    ) -> Self:
        return self._command("send", data, _sse_fields(event, id, retry))

    def error(
        self, message: str, *, event: str | None = None, id: str | None = None, retry: float | None = None
    ) -> Self:
        return self._command("error", message, _sse_fields(event, id, retry))

    def comment(self, text: str) -> Self:
        """Writes `text` as comment lines, such as a keep-alive."""
        return self._command("comment", text)


class StreamingStub[Script: _Script, Connection](PlainStub):
    """A stub that answers with a stream: a script, or a connection the test drives."""

    _script_kind: str
    _live_kind: str

    def _connection(self, admin: StubAdmin, id: str) -> Connection:
        raise NotImplementedError

    def _framing_fields(self) -> dict[str, JsonValue]:
        return {}

    def reply_script(self, script: Script, *, delay: float = 0) -> RegisteredStub:
        fields: dict[str, JsonValue] = {"steps": script.steps(), **self._framing_fields()}
        return self._answer(self._script_kind, fields, delay=delay, chunk_delay=script.chunk_delay)

    def reply_live(self, *, delay: float = 0) -> LiveStub[Connection]:
        """Holds the connection open; [LiveStub.await_connection] returns it once the client has connected."""
        return self._answer_live(self._live_kind, self._framing_fields(), self._connection, delay=delay)


class StreamStub(StreamingStub[EndedScript, LiveStream]):
    """A streaming `POST` stub with NDJSON or raw framing; see [SseStub] for server-sent events."""

    _script_kind = "stream"
    _live_kind = "live"
    _framing = Framing.RAW

    def framing(self, framing: Framing | Literal["ndjson", "raw"]) -> Self:
        """Sets the framing; an unknown value raises `ValueError` before any request."""
        return self._copy(_framing=Framing(framing))

    def _framing_fields(self) -> dict[str, JsonValue]:
        return {"framing": self._framing.value} if self._framing != Framing.RAW else {}

    def _connection(self, admin: StubAdmin, id: str) -> LiveStream:
        return LiveStream(admin, id)


class SseStub(StreamingStub[EndedSseScript, LiveSse]):
    """A server-sent events endpoint. It matches any HTTP method, so it serves both `EventSource` and APIs that stream
    over `POST`. It matches any method, so restrict it with a matcher, such as
    `.header("accept", "text/event-stream")`, when the path also serves other requests.

    ```python
    mokksy.sse("/events").reply_script(SseScript().send("hi", id="1"))
    ```
    """

    _script_kind = "sse"
    _live_kind = "sse.live"

    def __init__(self, admin: StubAdmin, path: str) -> None:
        super().__init__(admin, path, None)

    def _connection(self, admin: StubAdmin, id: str) -> LiveSse:
        return LiveSse(admin, id)
