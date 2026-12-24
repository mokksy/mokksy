from abc import abstractmethod
from collections.abc import Mapping, Sequence
from typing import Protocol, Self

from mokksy._errors import MokksyError
from mokksy._json import JsonValue
from mokksy._stub import RegisteredStub, Stub, StubAdmin, stream_is


class ChatApi(Protocol):
    """What the chat builders of every provider offer, under the same names.

    Use it for provider-neutral test helpers:

    ```python
    def ask_for_weather(chat: ChatApi) -> RegisteredStub:
        return chat.tool_call("get_weather", {"city": "Tallinn"}).reply_tool_calls()

    ask_for_weather(mokksy.openai.chat().model("gpt-6-luna"))
    ask_for_weather(mokksy.gemini.generate("gemini-2.0-flash"))
    ```
    """

    @abstractmethod
    def max_output_tokens(self, value: int) -> Self:
        """The output token limit, whatever the provider calls it, e.g. `max_completion_tokens` or `num_predict`."""
        ...

    @abstractmethod
    def user_message_contains(self, text: str) -> Self: ...

    @abstractmethod
    def system_message_contains(self, text: str) -> Self: ...

    @abstractmethod
    def tool_result_contains(self, text: str) -> Self:
        """A tool result in the history contains `text`."""
        ...

    @abstractmethod
    def tool_call(self, name: str, arguments: Mapping[str, JsonValue] | None = None, *, id: str | None = None) -> Self:
        """Adds a tool call to the reply."""
        ...

    @abstractmethod
    def delay_between_chunks(self, seconds: float) -> Self: ...

    @abstractmethod
    def reply_text(self, text: str) -> RegisteredStub: ...

    @abstractmethod
    def reply_stream(self, chunks: Sequence[str]) -> RegisteredStub: ...

    @abstractmethod
    def reply_tool_calls(self) -> RegisteredStub:
        """Replies with the tool calls and no text; raises [MokksyError] if there are none.

        For a stream, use `reply_stream([])`.
        """
        ...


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


class ToolCalls:
    """The tool calls of a [ChatApi] builder."""

    def __init__(self) -> None:
        self._tool_calls: list[JsonValue] = []

    def tool_call(self, name: str, arguments: Mapping[str, JsonValue] | None = None, *, id: str | None = None) -> Self:
        """Adds a tool call to the reply."""
        call: dict[str, JsonValue] = {"name": name, "arguments": dict(arguments or {})}
        if id is not None:
            call["id"] = id
        self._tool_calls.append(call)
        return self

    def _tool_call_fields(self) -> dict[str, JsonValue]:
        return {"toolCalls": [*self._tool_calls]} if self._tool_calls else {}

    def _require_tool_calls(self) -> None:
        if not self._tool_calls:
            raise MokksyError("reply_tool_calls() needs at least one tool_call()")


class ToolCallsStub(ToolCalls, StreamAwareStub):
    """A [StreamAwareStub] that replies with tool calls."""

    def __init__(self, admin: StubAdmin, path: str) -> None:
        ToolCalls.__init__(self)
        StreamAwareStub.__init__(self, admin, path)

    def reply_tool_calls(self) -> RegisteredStub:
        """Replies with the tool calls and no text; raises [MokksyError] if there are none."""
        self._require_tool_calls()
        return self._reply_as(self._kind, {}, stream=False)

    def _fields(self) -> dict[str, JsonValue]:
        return self._tool_call_fields()


class ChatStub(ToolCallsStub, ChatApi):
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

    def max_output_tokens(self, value: int) -> Self:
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
