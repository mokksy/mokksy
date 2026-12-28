from base64 import b64encode
from collections.abc import Mapping
from enum import Enum, StrEnum
from typing import Literal, Protocol, Self

from mokksy._duration import to_ms
from mokksy._json import JsonValue
from mokksy._stub import RegisteredStub, Stub, StubAdmin


class Framing(StrEnum):
    """How chunks go on the wire: SSE events, one NDJSON line per chunk, or the bytes as they are."""

    SSE = "sse"
    NDJSON = "ndjson"
    RAW = "raw"


class Absent(Enum):
    """No payload, so an empty frame; `None` is a payload, sent as JSON `null`."""

    DATA = 0


NO_DATA = Absent.DATA


class StreamScript:
    """Chunks, errors and an optional abort, each after its own delay in seconds.

    ```python
    StreamScript().chunk("hello").chunk({"n": 1}, delay=0.1).error("boom").abort(delay=0.2)
    ```

    A string chunk is sent as is, any other JSON value as compact JSON.

    On a WebSocket a chunk is a text frame, `chunk_bytes` a binary one, `close` sends the close frame and `error` is
    rejected.
    """

    def __init__(self) -> None:
        self._steps: list[JsonValue] = []

    def chunk(self, data: JsonValue, *, delay: float = 0, event: str | None = None) -> Self:
        """Sends `data` (an SSE `data:` line, an NDJSON line or raw bytes, depending on the framing)."""
        return self._step({"action": "chunk", "data": data}, delay, event)

    def error(self, message: str, *, delay: float = 0) -> Self:
        """Sends an error frame (SSE `event: error`) and keeps streaming."""
        return self._step({"action": "error", "data": message}, delay)

    def abort(self, *, delay: float = 0) -> Self:
        """Drops the connection mid-body; later steps are never sent."""
        return self._step({"action": "abort"}, delay)

    def chunk_bytes(self, data: bytes, *, delay: float = 0) -> Self:
        """Sends `data` as it is; a binary frame on a WebSocket."""
        return self._step({"action": "chunk", "dataBase64": b64encode(data).decode("ascii")}, delay)

    def close(self, code: int | None = None, reason: str | None = None, *, delay: float = 0) -> Self:
        """Closes a WebSocket, with an optional code and reason; later steps are never sent. HTTP streams reject it."""
        return self._step({"action": "close", **close_fields(code, reason)}, delay)

    def steps(self) -> list[JsonValue]:
        return list(self._steps)

    def _step(self, step: dict[str, JsonValue], delay: float, event: str | None = None) -> Self:
        if (delay_ms := to_ms(delay)) > 0:
            step["delayMs"] = delay_ms
        if event is not None:
            step["event"] = event
        self._steps.append(step)
        return self


def close_fields(code: int | None, reason: str | None) -> dict[str, JsonValue]:
    """The fields of a `close` step or command that were given."""
    fields: dict[str, JsonValue] = {}
    if code is not None:
        fields["code"] = code
    if reason is not None:
        fields["reason"] = reason
    return fields


class StreamAdmin(StubAdmin, Protocol):
    def stream_command(
        self, id: str, action: str, data: JsonValue | Absent = NO_DATA, event: str | None = None
    ) -> None:
        """Sends a command (`chunk`, `error`, `close`, `abort`) to the live stream `id`."""
        raise NotImplementedError


class LiveStream:
    """A connection held open by a `reply_live` stub; each call raises [MokksyError] unless the server delivers it."""

    def __init__(self, admin: StreamAdmin, id: str) -> None:
        self._admin = admin
        self._id = id

    @property
    def id(self) -> str:
        return self._id

    def chunk(self, data: JsonValue, *, event: str | None = None) -> Self:
        """Sends a frame; a string is sent as is, anything else as compact JSON."""
        self._admin.stream_command(self._id, "chunk", data, event)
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


class StreamStub(Stub):
    """A streaming `POST` stub: a [StreamScript] or a [LiveStream] driven from the test."""

    def __init__(self, admin: StubAdmin, path: str) -> None:
        super().__init__(admin, "POST", path)
        self._framing = Framing.SSE

    def framing(self, framing: Framing | Literal["sse", "ndjson", "raw"]) -> Self:
        """Sets the framing; an unknown value raises `ValueError` before any request."""
        self._framing = Framing(framing)
        return self

    def reply_script(self, script: StreamScript) -> RegisteredStub:
        fields: Mapping[str, JsonValue] = {
            "steps": script.steps(),
            **({"framing": self._framing.value} if self._framing != Framing.SSE else {}),
        }
        return self._reply("stream", fields)

    def reply_live(self) -> RegisteredStub:
        """Holds the connection open; call `await_live_stream` once the client has connected."""
        return self._reply("live", {"framing": self._framing.value} if self._framing != Framing.SSE else {})
