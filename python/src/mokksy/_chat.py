"""What the provider stubs share."""

from collections.abc import Mapping, Sequence
from typing import ClassVar, Protocol, Self, overload

from mokksy._json import JsonValue
from mokksy._match import Match
from mokksy._reply import (
    ToolCalls,
    given,
    items_of,
    require_content,
    require_int,
    retry_after_headers,
    tool_calls_of,
    vectors_of,
)
from mokksy._stub import RegisteredStub, Stub, stream_is


class ChatApi(Protocol):
    """What the chat builders of every provider offer, under the same names.

    Use it for provider-neutral test helpers:

    ```python
    def ask_for_weather(chat: ChatApi) -> RegisteredStub:
        return chat.reply(tool_call=ToolCall("get_weather", {"city": "Tallinn"}))

    ask_for_weather(mokksy.openai.chat().model("gpt-6-luna"))
    ask_for_weather(mokksy.gemini.generate_content())
    ```
    """

    def max_output_tokens(self, value: int) -> Self:
        """The output token limit, whatever the provider calls it, e.g. `max_completion_tokens` or `num_predict`."""
        raise NotImplementedError

    def user_message_contains(self, text: str) -> Self:
        raise NotImplementedError

    def system_message_contains(self, text: str) -> Self:
        raise NotImplementedError

    def tool_result_contains(self, text: str) -> Self:
        """A tool result in the history contains `text`."""
        raise NotImplementedError

    @overload
    def reply(self, *, text: str, tool_call: ToolCalls | None = None, delay: float = 0) -> RegisteredStub: ...
    @overload
    def reply(self, *, tool_call: ToolCalls, text: str | None = None, delay: float = 0) -> RegisteredStub: ...
    def reply(self, *, text: str | None = None, tool_call: ToolCalls | None = None, delay: float = 0) -> RegisteredStub:
        raise NotImplementedError

    def reply_text(self, text: str, *, tool_call: ToolCalls | None = None, delay: float = 0) -> RegisteredStub:
        raise NotImplementedError

    def reply_stream(
        self, chunks: Sequence[str], *, tool_call: ToolCalls | None = None, delay: float = 0, chunk_delay: float = 0
    ) -> RegisteredStub:
        raise NotImplementedError

    def reply_error(
        self, status: int, *, message: str, retry_after: float | None = None, delay: float = 0
    ) -> RegisteredStub:
        raise NotImplementedError


class ProviderStub(Stub):
    """A stub of a provider's endpoint; `reply_error` sends that provider's error body."""

    _provider: str
    """The prefix of the error kind, such as `openai`."""
    _error_offset: ClassVar[bool] = False
    """Whether the replies carry a `stream` condition, which an error has to offset."""

    def reply_error(
        self, status: int, *, message: str, retry_after: float | None = None, delay: float = 0
    ) -> RegisteredStub:
        return self._fail(status, message, None, retry_after, delay)

    def _route(self, verb: str) -> tuple[str, bool]:
        """The path of the replies of `verb`, and whether it is a regular expression."""
        return self._path, False

    def _error_route(self) -> tuple[str, bool]:
        return self._route("")

    def _fail(
        self, status: int, message: str, type: str | None, retry_after: float | None, delay: float
    ) -> RegisteredStub:
        path, regex = self._error_route()
        fields = given(message=message, type=type, headers=retry_after_headers(retry_after))
        return self._answer_error(
            f"{self._provider}.error",
            status,
            fields,
            delay=delay,
            path=path,
            path_is_regex=regex,
            offset=self._error_offset,
        )


class TypedErrorStub(ProviderStub):
    """A [ProviderStub] whose error body has a `type`."""

    def reply_error(
        self,
        status: int,
        *,
        message: str,
        type: str | None = None,
        retry_after: float | None = None,
        delay: float = 0,
    ) -> RegisteredStub:
        return self._fail(status, message, type, retry_after, delay)


class ModelInputStub(ProviderStub):
    """An endpoint whose request names a `model` and has an `input`."""

    def model(self, name: str) -> Self:
        return self._only("/model", name)

    def input_contains(self, text: str) -> Self:
        return self.body("/input", Match.contains(text))


class EmbedStub(ModelInputStub):
    """An embeddings endpoint of OpenAI's shape."""

    _kind: str

    def reply_embeddings(self, first: Sequence[float], *rest: Sequence[float], delay: float = 0) -> RegisteredStub:
        """Replies with these vectors in order."""
        return self._answer(self._kind, {"embeddings": vectors_of((first, *rest))}, delay=delay)


class GenerationStub(ProviderStub):
    """A text generation endpoint. A provider supplies its request pointers and reply kind."""

    _kind: str
    """The reply kind; its stream is `<kind>.stream`."""
    _temperature = "/temperature"
    _top_p = "/top_p"
    _max_tokens: str
    _streams_by_default = False
    """What the API does when the request has no `stream` flag."""
    _error_offset = True

    def model(self, name: str) -> Self:
        return self._only("/model", name)

    def temperature(self, value: float) -> Self:
        return self._only(self._temperature, Match.near(value))

    def top_p(self, value: float) -> Self:
        return self._only(self._top_p, Match.near(value))

    def max_output_tokens(self, value: int) -> Self:
        """The output token limit, whatever the provider calls it, e.g. `max_completion_tokens` or `num_predict`."""
        require_int(value, "max_output_tokens")
        return self._only(self._max_tokens, value)

    def _generate(
        self,
        stream: bool,
        fields: Mapping[str, JsonValue],
        *,
        tool_call: ToolCalls | None = None,
        delay: float = 0,
        chunk_delay: float | None = None,
    ) -> RegisteredStub:
        return self._answer(
            f"{self._kind}.stream" if stream else self._kind,
            given(**fields, toolCalls=tool_calls_of(tool_call)),
            delay=delay,
            chunk_delay=chunk_delay,
            match=[stream_is(stream, self._streams_by_default)],
        )


class ChatStub(GenerationStub):
    """A chat endpoint. A buffered reply answers when the request does not ask for a stream, `reply_stream` when it
    does, and `reply_error` both."""

    _user_message = "/messages/[role=user]/content"
    _system_message = "/messages/[role=system]/content"
    _tool_result = "/messages/[role=tool]/content"

    def user_message_contains(self, text: str) -> Self:
        return self.body(self._user_message, Match.contains(text))

    def system_message_contains(self, text: str) -> Self:
        return self.body(self._system_message, Match.contains(text))

    def tool_result_contains(self, text: str) -> Self:
        """A tool result in the history contains `text`."""
        return self.body(self._tool_result, Match.contains(text))

    @overload
    def reply(self, *, text: str, tool_call: ToolCalls | None = None, delay: float = 0) -> RegisteredStub: ...
    @overload
    def reply(self, *, tool_call: ToolCalls, text: str | None = None, delay: float = 0) -> RegisteredStub: ...
    def reply(self, *, text: str | None = None, tool_call: ToolCalls | None = None, delay: float = 0) -> RegisteredStub:
        require_content(text=text, tool_call=tool_call)
        return self._generate(False, {"text": text}, tool_call=tool_call, delay=delay)

    def reply_text(self, text: str, *, tool_call: ToolCalls | None = None, delay: float = 0) -> RegisteredStub:
        return self._generate(False, {"text": text}, tool_call=tool_call, delay=delay)

    def reply_stream(
        self, chunks: Sequence[str], *, tool_call: ToolCalls | None = None, delay: float = 0, chunk_delay: float = 0
    ) -> RegisteredStub:
        """One event per chunk."""
        return self._generate(
            True, {"chunks": items_of(chunks, "chunks")}, tool_call=tool_call, delay=delay, chunk_delay=chunk_delay
        )


class MessageChatStub(TypedErrorStub, ChatStub):
    """A chat endpoint whose replies have a finish reason and a message id: OpenAI chat and Anthropic messages."""

    @overload
    def reply(
        self,
        *,
        text: str,
        tool_call: ToolCalls | None = None,
        finish_reason: str | None = None,
        message_id: str | None = None,
        delay: float = 0,
    ) -> RegisteredStub: ...
    @overload
    def reply(
        self,
        *,
        tool_call: ToolCalls,
        text: str | None = None,
        finish_reason: str | None = None,
        message_id: str | None = None,
        delay: float = 0,
    ) -> RegisteredStub: ...
    def reply(
        self,
        *,
        text: str | None = None,
        tool_call: ToolCalls | None = None,
        finish_reason: str | None = None,
        message_id: str | None = None,
        delay: float = 0,
    ) -> RegisteredStub:
        require_content(text=text, tool_call=tool_call)
        fields: dict[str, JsonValue] = {"text": text, "finishReason": finish_reason, "messageId": message_id}
        return self._generate(False, fields, tool_call=tool_call, delay=delay)

    def reply_text(
        self,
        text: str,
        *,
        tool_call: ToolCalls | None = None,
        finish_reason: str | None = None,
        message_id: str | None = None,
        delay: float = 0,
    ) -> RegisteredStub:
        return self.reply(
            text=text, tool_call=tool_call, finish_reason=finish_reason, message_id=message_id, delay=delay
        )

    def reply_stream(
        self,
        chunks: Sequence[str],
        *,
        tool_call: ToolCalls | None = None,
        finish_reason: str | None = None,
        message_id: str | None = None,
        delay: float = 0,
        chunk_delay: float = 0,
    ) -> RegisteredStub:
        """One event per chunk."""
        fields: dict[str, JsonValue] = {
            "chunks": items_of(chunks, "chunks"),
            "finishReason": finish_reason,
            "messageId": message_id,
        }
        return self._generate(True, fields, tool_call=tool_call, delay=delay, chunk_delay=chunk_delay)
