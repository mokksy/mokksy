from collections.abc import Sequence
from typing import Self

from mokksy._chat import ChatApi, InputStub, StreamAwareStub, ToolCallsStub
from mokksy._json import JsonValue
from mokksy._stub import RegisteredStub, Stub, StubAdmin


class _OllamaOptions(Stub):
    """Ollama sampling `options`."""

    def temperature(self, value: float) -> Self:
        return self.match_near("/options/temperature", value)

    def top_p(self, value: float) -> Self:
        return self.match_near("/options/top_p", value)

    def top_k(self, value: int) -> Self:
        return self.match_equals("/options/top_k", value)

    def seed(self, value: int) -> Self:
        return self.match_equals("/options/seed", value)

    def max_output_tokens(self, value: int) -> Self:
        return self.match_equals("/options/num_predict", value)


class OllamaChatStub(_OllamaOptions, ToolCallsStub, ChatApi):
    """Ollama `/api/chat`; a stream carries tool calls before its final line.

    `reply_text` answers `stream: false`; `reply_stream` answers `stream: true` or omitted, as Ollama streams by default.
    """

    _stream_default = True
    _kind = "ollama.chat"

    def user_message_contains(self, text: str) -> Self:
        return self.match_contains("/messages/[role=user]/content", text)

    def system_message_contains(self, text: str) -> Self:
        return self.match_contains("/messages/[role=system]/content", text)

    def tool_result(self, name: str) -> Self:
        """The history holds a result of the tool `name`."""
        return self.match_equals("/messages/[role=tool]/tool_name", name)

    def tool_result_contains(self, text: str) -> Self:
        """A tool result in the history contains `text`."""
        return self.match_contains("/messages/[role=tool]/content", text)


class OllamaGenerateStub(_OllamaOptions, StreamAwareStub):
    """Ollama `/api/generate`; streams by default, like [OllamaChatStub]."""

    _stream_default = True
    _kind = "ollama.generate"

    def prompt_contains(self, text: str) -> Self:
        return self.match_contains("/prompt", text)

    def system_contains(self, text: str) -> Self:
        return self.match_contains("/system", text)


class OllamaEmbedStub(InputStub):
    """Ollama `/api/embed`."""

    def reply_embeddings(self, *vectors: Sequence[float]) -> RegisteredStub:
        """Replies with these vectors in order as `embeddings`."""
        embeddings: list[JsonValue] = [[*v] for v in vectors]
        return self._reply("ollama.embed", {"embeddings": embeddings})


class Ollama:
    """The Ollama endpoints of a client: `client.ollama.chat()`."""

    def __init__(self, admin: StubAdmin) -> None:
        self._admin = admin

    def chat(self) -> OllamaChatStub:
        return OllamaChatStub(self._admin, "/api/chat")

    def generate(self) -> OllamaGenerateStub:
        return OllamaGenerateStub(self._admin, "/api/generate")

    def embed(self) -> OllamaEmbedStub:
        return OllamaEmbedStub(self._admin, "/api/embed")
