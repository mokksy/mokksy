from collections.abc import Sequence
from typing import Self

from mokksy._chat import ChatApi, ChatStub, InputStub, ToolCallsStub
from mokksy._json import JsonValue
from mokksy._stub import RegisteredStub, StubAdmin


class OpenAIChatStub(ChatStub):
    """OpenAI chat completions; unlike Anthropic messages it can match `seed`."""

    _kind = "openai.chat"
    _system_path = "/messages/[role=system]/content"
    _max_tokens_path = "/max_completion_tokens"

    def seed(self, value: int) -> Self:
        return self.match_equals("/seed", value)

    def tool_result_contains(self, text: str) -> Self:
        """A tool result in the history contains `text`."""
        return self.match_contains("/messages/[role=tool]/content", text)


class ResponsesStub(ToolCallsStub, ChatApi):
    """OpenAI Responses API."""

    _kind = "openai.responses"

    def temperature(self, value: float) -> Self:
        return self.match_near("/temperature", value)

    def top_p(self, value: float) -> Self:
        return self.match_near("/top_p", value)

    def max_output_tokens(self, value: int) -> Self:
        return self.match_equals("/max_output_tokens", value)

    def tool_result_contains(self, text: str) -> Self:
        """A tool result in the history contains `text`."""
        return self.match_contains("/input/[type=function_call_output]/output", text)

    def instructions_contains(self, text: str) -> Self:
        return self.match_contains("/instructions", text)

    def system_message_contains(self, text: str) -> Self:
        """Same as `instructions_contains`."""
        return self.instructions_contains(text)

    def input_contains(self, text: str) -> Self:
        """Any string under `input` matches: text, image URL, file id or name."""
        return self.match_contains("/input", text)

    def user_message_contains(self, text: str) -> Self:
        return self.input_contains(text)


class EmbeddingsStub(InputStub):
    """OpenAI embeddings."""

    def reply_embeddings(self, *vectors: Sequence[float]) -> RegisteredStub:
        """Replies with these vectors in order as `data[i].embedding`, base64-encoded if the request asks for it."""
        return self._reply("openai.embeddings", {"embeddings": [[*v] for v in vectors]})


class ModerationStub(InputStub):
    """OpenAI moderation: the categories given are flagged; the rest are not."""

    def __init__(self, admin: StubAdmin, path: str) -> None:
        super().__init__(admin, path)
        self._categories: tuple[JsonValue, ...] = ()

    def category(self, name: str, score: float, input_types: Sequence[str] | None = None) -> Self:
        category: dict[str, JsonValue] = {"name": name, "score": score}
        if input_types is not None:
            category["inputTypes"] = [*input_types]
        return self._copy(_categories=(*self._categories, category))

    def reply_flagged(self, flagged: bool) -> RegisteredStub:
        return self._reply(
            "openai.moderation", {"categories": [*self._categories], **({"flagged": True} if flagged else {})}
        )


class OpenAI:
    """The OpenAI endpoints of a client: `client.openai.chat()`."""

    def __init__(self, admin: StubAdmin) -> None:
        self._admin = admin

    def chat(self) -> OpenAIChatStub:
        return OpenAIChatStub(self._admin, "/v1/chat/completions")

    def responses(self) -> ResponsesStub:
        return ResponsesStub(self._admin, "/v1/responses")

    def embeddings(self) -> EmbeddingsStub:
        return EmbeddingsStub(self._admin, "/v1/embeddings")

    def moderation(self) -> ModerationStub:
        return ModerationStub(self._admin, "/v1/moderations")
