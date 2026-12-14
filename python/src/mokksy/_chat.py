from collections.abc import Mapping, Sequence
from typing import Self

from mokksy._errors import MokksyError
from mokksy._json import JsonValue
from mokksy._stub import RegisteredStub, Stub, StubAdmin, stream_is


class ModelStub(Stub):
    """A `POST` stub matching the request's `model`."""

    def __init__(self, admin: StubAdmin, path: str) -> None:
        super().__init__(admin, "POST", path)

    def model(self, name: str) -> Self:
        return self.match_equals("/model", name)


class InputStub(ModelStub):
    """A [ModelStub] that can also match the `input` of the request."""

    def input_contains(self, text: str) -> Self:
        return self.match_contains("/input", text)


class StreamAwareStub(ModelStub):
    """A stub whose `reply_text` answers `stream: false` and `reply_stream` answers `stream: true`.

    An absent `stream` flag counts as the API's default. Errors get priority 1 to win against an equally specific reply.
    """

    _error_priority = 1
    _stream_default = False

    _kind: str

    def reply_text(self, text: str) -> RegisteredStub:
        """Buffered JSON; answers when `stream` is false (or omitted, if that is the API's default)."""
        return self._reply_as(self._kind, {"text": text}, stream=False)

    def reply_stream(self, chunks: Sequence[str]) -> RegisteredStub:
        """Server-sent events or NDJSON, one frame per chunk; answers `stream: true` (or omitted, if that is the default)."""
        return self._reply_as(f"{self._kind}.stream", {"chunks": [*chunks]}, stream=True)

    def _fields(self) -> dict[str, JsonValue]:
        """Reply fields every reply of the builder carries, such as tool calls."""
        return {}

    def _reply_as(self, kind: str, fields: Mapping[str, JsonValue], *, stream: bool) -> RegisteredStub:
        return self._reply(kind, {**fields, **self._fields()}, [stream_is(stream, self._stream_default)])


class ToolCallsStub(StreamAwareStub):
    """A [StreamAwareStub] that replies with tool calls."""

    def __init__(self, admin: StubAdmin, path: str) -> None:
        super().__init__(admin, path)
        self._tool_calls: list[JsonValue] = []

    def tool_call(self, name: str, arguments: Mapping[str, JsonValue] | None = None, *, id: str | None = None) -> Self:
        """Adds a tool call to the reply."""
        call: dict[str, JsonValue] = {"name": name, "arguments": dict(arguments or {})}
        if id is not None:
            call["id"] = id
        self._tool_calls.append(call)
        return self

    def reply_tool_calls(self) -> RegisteredStub:
        """Replies with the tool calls and no text; raises [MokksyError] if there are none."""
        if not self._tool_calls:
            raise MokksyError("reply_tool_calls() needs at least one tool_call()")
        return self._reply_as(self._kind, {}, stream=False)

    def _fields(self) -> dict[str, JsonValue]:
        return {"toolCalls": [*self._tool_calls]} if self._tool_calls else {}


class ChatStub(ToolCallsStub):
    """A chat API shaped like OpenAI chat completions; subclasses set what differs per provider."""

    _system_path: str
    _max_tokens_path: str

    def __init__(self, admin: StubAdmin, path: str) -> None:
        super().__init__(admin, path)
        self._finish: str | None = None

    def temperature(self, value: float) -> Self:
        return self.match_near("/temperature", value)

    def top_p(self, value: float) -> Self:
        return self.match_near("/top_p", value)

    def max_tokens(self, value: int) -> Self:
        return self.match_equals(self._max_tokens_path, value)

    def user_message_contains(self, text: str) -> Self:
        return self.match_contains("/messages/[role=user]/content", text)

    def system_message_contains(self, text: str) -> Self:
        return self.match_contains(self._system_path, text)

    def finish_reason(self, value: str) -> Self:
        """Overrides the finish reason, which otherwise follows from the reply."""
        self._finish = value
        return self

    def _fields(self) -> dict[str, JsonValue]:
        return super()._fields() | ({"finishReason": self._finish} if self._finish is not None else {})
