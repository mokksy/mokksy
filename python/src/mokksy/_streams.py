import copy
from base64 import b64encode
from enum import StrEnum
from typing import Literal, Protocol, Self

from mokksy._duration import to_ms
from mokksy._json import JsonValue
from mokksy._reply import NO_DATA, Absent, require_int
from mokksy._stub import PlainStub, RegisteredStub, StubAdmin


class Framing(StrEnum):
    """How chunks go on the wire: SSE events, one NDJSON line per chunk, or the bytes as they are."""

    SSE = "sse"
    NDJSON = "ndjson"
    RAW = "raw"


class EndedScript:
    """A script after `close` or `abort`: ready to reply with, with no further steps."""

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


class StreamScript(EndedScript):
    """Messages, errors and how it ends, each step after its own delay in seconds. Immutable: every step returns a new
    script.

    ```python
    StreamScript().send("hello").send({"n": 1}, delay=0.1).error("boom").abort(delay=0.2)
    ```

    A string is sent as is, any other JSON value as compact JSON.

    On a WebSocket `send` is a text frame, `send_bytes` a binary one, `close` sends the close frame and `error` is
    rejected.
    """

    def send(self, data: JsonValue, *, delay: float = 0, event: str | None = None) -> Self:
        """Sends `data` (an SSE `data:` line, an NDJSON line or raw bytes, depending on the framing)."""
        return self._step({"action": "send", "data": copy.deepcopy(data)}, delay, event)

    def send_bytes(self, data: bytes, *, delay: float = 0) -> Self:
        """Sends `data` as it is; a binary frame on a WebSocket."""
        return self._step({"action": "send", "dataBase64": b64encode(data).decode("ascii")}, delay)

    def error(self, message: str, *, delay: float = 0) -> Self:
        """Sends an error frame (SSE `event: error`) and keeps streaming."""
        return self._step({"action": "error", "data": message}, delay)

    def close(self, code: int | None = None, reason: str | None = None, *, delay: float = 0) -> EndedScript:
        """Closes a WebSocket, with an optional code and reason. HTTP streams reject it."""
        return self._end({"action": "close", **close_fields(code, reason)}, delay)

    def abort(self, *, delay: float = 0) -> EndedScript:
        """Drops the connection mid-body."""
        return self._end({"action": "abort"}, delay)

    def _end(self, step: dict[str, JsonValue], delay: float) -> EndedScript:
        ended = EndedScript(chunk_delay=self._chunk_delay)
        ended._steps = self._step(step, delay)._steps
        return ended

    def _step(self, step: dict[str, JsonValue], delay: float, event: str | None = None) -> Self:
        if (delay_ms := to_ms(delay)) > 0:
            step["delayMs"] = delay_ms
        if event is not None:
            step["event"] = event
        script = copy.copy(self)
        script._steps = (*self._steps, step)
        return script


def close_fields(code: int | None, reason: str | None) -> dict[str, JsonValue]:
    """The fields of a `close` step or command that were given."""
    fields: dict[str, JsonValue] = {}
    if code is not None:
        require_int(code, "code")
        fields["code"] = code
    if reason is not None:
        fields["reason"] = reason
    return fields


class StreamAdmin(StubAdmin, Protocol):
    def stream_command(
        self, id: str, action: str, data: JsonValue | Absent = NO_DATA, event: str | None = None
    ) -> None:
        """Sends a command (`send`, `error`, `close`, `abort`) to the live stream `id`."""
        raise NotImplementedError


class LiveStream:
    """A connection held open by a `reply_live` stub; each call raises [MokksyError] unless the server delivers it."""

    def __init__(self, admin: StreamAdmin, id: str) -> None:
        self._admin = admin
        self._id = id

    @property
    def id(self) -> str:
        return self._id

    def send(self, data: JsonValue, *, event: str | None = None) -> Self:
        """Sends a frame; a string is sent as is, anything else as compact JSON."""
        self._admin.stream_command(self._id, "send", data, event)
        return self

    def error(self, message: str) -> Self:
        """Sends an error frame (SSE `event: error`) and keeps the stream open."""
        self._admin.stream_command(self._id, "error", message)
        return self

    def close(self) -> None:
        """Ends the body cleanly."""
        self._admin.stream_command(self._id, "close")

    def abort(self) -> None:
        """Drops the connection mid-body."""
        self._admin.stream_command(self._id, "abort")


class StreamStub(PlainStub):
    """A streaming `POST` stub: a [StreamScript] or a [LiveStream] driven from the test."""

    _framing = Framing.SSE

    def framing(self, framing: Framing | Literal["sse", "ndjson", "raw"]) -> Self:
        """Sets the framing; an unknown value raises `ValueError` before any request."""
        return self._copy(_framing=Framing(framing))

    def reply_script(self, script: EndedScript, *, delay: float = 0) -> RegisteredStub:
        fields: dict[str, JsonValue] = {"steps": script.steps(), **self._framing_fields()}
        return self._answer("stream", fields, delay=delay, chunk_delay=script.chunk_delay)

    def reply_live(self, *, delay: float = 0) -> RegisteredStub:
        """Holds the connection open; call `await_live_stream` once the client has connected."""
        return self._answer("live", self._framing_fields(), delay=delay)

    def _framing_fields(self) -> dict[str, JsonValue]:
        return {"framing": self._framing.value} if self._framing != Framing.SSE else {}
