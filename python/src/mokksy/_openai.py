from collections.abc import Sequence
from dataclasses import dataclass
from typing import Self, overload

from mokksy._chat import ChatStub, EmbedStub, MessageChatStub, ModelInputStub, TypedErrorStub
from mokksy._json import JsonValue
from mokksy._reply import given, items_of, many, require_content, require_int, require_number
from mokksy._stub import RegisteredStub, StubAdmin


class OpenAIChatStub(MessageChatStub):
    """OpenAI chat completions; unlike Anthropic messages it can match `seed`."""

    _provider = "openai"
    _kind = "openai.chat"
    _max_tokens = "/max_completion_tokens"

    def seed(self, value: int) -> Self:
        require_int(value, "seed")
        return self._only("/seed", value)


class ResponsesStub(TypedErrorStub, ChatStub):
    """OpenAI Responses API."""

    _provider = "openai"
    _kind = "openai.responses"
    _max_tokens = "/max_output_tokens"
    _user_message = "/input"
    _system_message = "/instructions"
    _tool_result = "/input/[type=function_call_output]/output"

    def instructions_contains(self, text: str) -> Self:
        return self.system_message_contains(text)

    def input_contains(self, text: str) -> Self:
        """Any string under `input` matches: text, image URL, file id or name. Same as `user_message_contains`."""
        return self.user_message_contains(text)


class EmbeddingsStub(TypedErrorStub, EmbedStub):
    """OpenAI embeddings: the vectors are `data[i].embedding`, base64-encoded if the request asks for it."""

    _provider = "openai"
    _kind = "openai.embeddings"


@dataclass(frozen=True)
class ModerationCategory:
    """A category of a moderation reply."""

    name: str
    score: float
    input_types: Sequence[str] | None = None


type ModerationCategories = ModerationCategory | tuple[ModerationCategory, *tuple[ModerationCategory, ...]]


def _categories(category: "ModerationCategories | None") -> list[ModerationCategory]:
    categories = many(category, ModerationCategory, "category") or []
    for c in categories:
        require_number(c.score, "score")
    return categories


class ModerationStub(TypedErrorStub, ModelInputStub):
    """OpenAI moderation: the categories given are reported; the rest are not."""

    _provider = "openai"

    @overload
    def reply(
        self, *, flagged: bool, category: ModerationCategories | None = None, delay: float = 0
    ) -> RegisteredStub: ...
    @overload
    def reply(
        self, *, category: ModerationCategories, flagged: bool | None = None, delay: float = 0
    ) -> RegisteredStub: ...
    def reply(
        self, *, flagged: bool | None = None, category: ModerationCategories | None = None, delay: float = 0
    ) -> RegisteredStub:
        require_content(flagged=flagged, category=category)
        categories: list[JsonValue] = [
            given(
                name=c.name,
                score=c.score,
                inputTypes=None if c.input_types is None else items_of(c.input_types, "input_types"),
            )
            for c in _categories(category)
        ]
        fields = given(categories=categories, flagged=flagged or None)
        return self._answer("openai.moderation", fields, delay=delay)


class OpenAI:
    """The OpenAI endpoints, `mokksy.openai`."""

    def __init__(self, admin: StubAdmin) -> None:
        self._admin = admin

    def chat(self) -> OpenAIChatStub:
        return OpenAIChatStub(self._admin, "/v1/chat/completions")

    def responses(self) -> ResponsesStub:
        return ResponsesStub(self._admin, "/v1/responses")

    def embeddings(self) -> EmbeddingsStub:
        return EmbeddingsStub(self._admin, "/v1/embeddings")

    def moderations(self) -> ModerationStub:
        return ModerationStub(self._admin, "/v1/moderations")
