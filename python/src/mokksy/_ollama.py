from collections.abc import Sequence
from typing import Self, overload

from mokksy._chat import ChatStub, EmbedStub, GenerationStub
from mokksy._json import JsonValue
from mokksy._match import Match
from mokksy._reply import ToolCalls, items_of, require_content, require_int
from mokksy._stub import RegisteredStub, StubAdmin


class _OllamaStub(GenerationStub):
    """Ollama sampling `options`; both endpoints stream by default."""

    _provider = "ollama"
    _temperature = "/options/temperature"
    _top_p = "/options/top_p"
    _max_tokens = "/options/num_predict"
    _streams_by_default = True

    def top_k(self, value: int) -> Self:
        require_int(value, "top_k")
        return self._only("/options/top_k", value)

    def seed(self, value: int) -> Self:
        require_int(value, "seed")
        return self._only("/options/seed", value)


class OllamaChatStub(_OllamaStub, ChatStub):
    """Ollama `/api/chat`: a buffered reply answers `stream: false`; `reply_stream` answers `stream: true` or omitted."""

    _kind = "ollama.chat"

    def tool_result(self, name: str) -> Self:
        """The history holds a result of the tool `name`."""
        return self.body("/messages/[role=tool]/tool_name", name)

    @overload
    def reply(
        self, *, text: str, tool_call: ToolCalls | None = None, finish_reason: str | None = None, delay: float = 0
    ) -> RegisteredStub: ...
    @overload
    def reply(
        self, *, tool_call: ToolCalls, text: str | None = None, finish_reason: str | None = None, delay: float = 0
    ) -> RegisteredStub: ...
    def reply(
        self,
        *,
        text: str | None = None,
        tool_call: ToolCalls | None = None,
        finish_reason: str | None = None,
        delay: float = 0,
    ) -> RegisteredStub:
        require_content(text=text, tool_call=tool_call)
        return self._generate(False, {"text": text, "finishReason": finish_reason}, tool_call=tool_call, delay=delay)

    def reply_text(
        self, text: str, *, tool_call: ToolCalls | None = None, finish_reason: str | None = None, delay: float = 0
    ) -> RegisteredStub:
        return self.reply(text=text, tool_call=tool_call, finish_reason=finish_reason, delay=delay)

    def reply_stream(
        self,
        chunks: Sequence[str],
        *,
        tool_call: ToolCalls | None = None,
        finish_reason: str | None = None,
        delay: float = 0,
        chunk_delay: float = 0,
    ) -> RegisteredStub:
        """One line per chunk; tool calls go before the final line."""
        fields: dict[str, JsonValue] = {"chunks": items_of(chunks, "chunks"), "finishReason": finish_reason}
        return self._generate(True, fields, tool_call=tool_call, delay=delay, chunk_delay=chunk_delay)


class OllamaGenerateStub(_OllamaStub):
    """Ollama `/api/generate`; streams as [OllamaChatStub] does."""

    _kind = "ollama.generate"

    def prompt_contains(self, text: str) -> Self:
        return self.body("/prompt", Match.contains(text))

    def system_contains(self, text: str) -> Self:
        return self.body("/system", Match.contains(text))

    def reply(self, *, text: str, finish_reason: str | None = None, delay: float = 0) -> RegisteredStub:
        return self._generate(False, {"text": text, "finishReason": finish_reason}, delay=delay)

    def reply_text(self, text: str, *, finish_reason: str | None = None, delay: float = 0) -> RegisteredStub:
        return self.reply(text=text, finish_reason=finish_reason, delay=delay)

    def reply_stream(
        self, chunks: Sequence[str], *, finish_reason: str | None = None, delay: float = 0, chunk_delay: float = 0
    ) -> RegisteredStub:
        fields: dict[str, JsonValue] = {"chunks": items_of(chunks, "chunks"), "finishReason": finish_reason}
        return self._generate(True, fields, delay=delay, chunk_delay=chunk_delay)


class OllamaEmbedStub(EmbedStub):
    """Ollama `/api/embed`: the vectors are `embeddings`."""

    _provider = "ollama"
    _kind = "ollama.embed"


class Ollama:
    """The Ollama endpoints, `mokksy.ollama`."""

    def __init__(self, admin: StubAdmin) -> None:
        self._admin = admin

    def chat(self) -> OllamaChatStub:
        return OllamaChatStub(self._admin, "/api/chat")

    def generate(self) -> OllamaGenerateStub:
        return OllamaGenerateStub(self._admin, "/api/generate")

    def embed(self) -> OllamaEmbedStub:
        return OllamaEmbedStub(self._admin, "/api/embed")
