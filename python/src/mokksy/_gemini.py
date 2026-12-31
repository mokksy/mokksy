import json
import re
from collections.abc import Mapping, Sequence
from dataclasses import asdict, dataclass
from typing import Never, Self, TypedDict, cast, overload

from mokksy._chat import ChatStub, TypedErrorStub
from mokksy._json import JsonValue
from mokksy._match import Match
from mokksy._reply import (
    ToolCalls,
    given,
    items_of,
    many,
    require_content,
    require_count,
    require_int,
    tool_calls_of,
    vectors_of,
)
from mokksy._stub import RegisteredStub, StubAdmin

GeminiPart = Mapping[str, JsonValue]
"""A Gemini `Part`, sent as given, e.g. `{"inlineData": {"mimeType": ..., "data": ...}}`."""

type GeminiParts = GeminiPart | tuple[GeminiPart, *tuple[GeminiPart, ...]]


class GeminiUsage(TypedDict, total=False):
    """`usageMetadata` fields that replace the computed counts; the total is recomputed unless set."""

    promptTokenCount: int
    candidatesTokenCount: int
    cachedContentTokenCount: int
    thoughtsTokenCount: int
    toolUsePromptTokenCount: int
    totalTokenCount: int


@dataclass(frozen=True)
class SafetyRating:
    """A `SafetyRating` of the candidate, or of `promptFeedback` of a blocked prompt."""

    category: str
    probability: str


type SafetyRatings = SafetyRating | tuple[SafetyRating, *tuple[SafetyRating, ...]]


def _route(models: str, model: str | None, verb: str) -> tuple[str, bool]:
    """The route of `verb` under `.../models/`, on any model unless one is given; a `(a|b)` verb answers either."""
    if model is not None and not verb.startswith("("):
        return f"{models}{model}:{verb}", False

    def escape(text: str) -> str:
        return re.sub(r"[.*+?^${}()|\[\]\\]", r"\\\g<0>", text)

    return f"{escape(models)}{'[^/:]+' if model is None else escape(model)}:{verb}", True


class _GeminiModel(TypedErrorStub):
    """A Gemini endpoint, on the model in its path."""

    _provider = "gemini"
    _verbs: str
    """The verb after the model, or several as `(a|b)`."""
    _model_name: str | None = None

    def model(self, name: str) -> Self:
        """The model of the route, also the model version of a generated reply; any model unless set."""
        return self._copy(_model_name=name)

    def _route(self, verb: str) -> tuple[str, bool]:
        return _route(self._path, self._model_name, verb or self._verbs)


class GeminiStub(_GeminiModel, ChatStub):
    """Gemini `generateContent` and `streamGenerateContent`; the model is part of the path."""

    _kind = "gemini.generate"
    _verbs = "(generateContent|streamGenerateContent)"
    _error_offset = False
    _temperature = "/generationConfig/temperature"
    _top_p = "/generationConfig/topP"
    _max_tokens = "/generationConfig/maxOutputTokens"
    _user_message = "/contents/[role=user]/parts"
    _system_message = "/systemInstruction"
    _tool_result = "/contents/*/parts/*/functionResponse/response"

    def top_k(self, value: float) -> Self:
        return self._only("/generationConfig/topK", Match.near(value))

    def seed(self, value: int) -> Self:
        require_int(value, "seed")
        return self._only("/generationConfig/seed", value)

    def tool_result(self, name: str) -> Self:
        """The history holds a result of the function `name`. It stays there on later turns, so consider `once()`."""
        return self.body("/contents/*/parts/*/functionResponse/name", name)

    @overload
    def reply(
        self,
        *,
        text: str,
        tool_call: ToolCalls | None = None,
        part: GeminiParts | None = None,
        finish_reason: str | None = None,
        message_id: str | None = None,
        usage: GeminiUsage | None = None,
        safety_rating: SafetyRatings | None = None,
        delay: float = 0,
    ) -> RegisteredStub: ...
    @overload
    def reply(
        self,
        *,
        tool_call: ToolCalls,
        text: str | None = None,
        part: GeminiParts | None = None,
        finish_reason: str | None = None,
        message_id: str | None = None,
        usage: GeminiUsage | None = None,
        safety_rating: SafetyRatings | None = None,
        delay: float = 0,
    ) -> RegisteredStub: ...
    @overload
    def reply(
        self,
        *,
        part: GeminiParts,
        text: str | None = None,
        tool_call: ToolCalls | None = None,
        finish_reason: str | None = None,
        message_id: str | None = None,
        usage: GeminiUsage | None = None,
        safety_rating: SafetyRatings | None = None,
        delay: float = 0,
    ) -> RegisteredStub: ...
    @overload
    def reply(
        self,
        *,
        block_reason: str,
        finish_reason: str | None = None,
        message_id: str | None = None,
        usage: GeminiUsage | None = None,
        safety_rating: SafetyRatings | None = None,
        delay: float = 0,
    ) -> RegisteredStub:
        """A blocked prompt: no candidates, so no content; `promptFeedback.blockReason` is set, e.g. `SAFETY`."""

    def reply(
        self,
        *,
        text: str | None = None,
        tool_call: ToolCalls | None = None,
        part: GeminiParts | None = None,
        block_reason: str | None = None,
        finish_reason: str | None = None,
        message_id: str | None = None,
        usage: GeminiUsage | None = None,
        safety_rating: SafetyRatings | None = None,
        delay: float = 0,
    ) -> RegisteredStub:
        require_content(text=text, tool_call=tool_call, part=part, block_reason=block_reason)
        _require_unblocked(block_reason, text=text, tool_call=tool_call, part=part)
        fields = given(text=text, blockReason=block_reason, finishReason=finish_reason, messageId=message_id)
        return self._content(False, fields, tool_call, part, usage, safety_rating, delay=delay)

    def reply_text(
        self,
        text: str,
        *,
        tool_call: ToolCalls | None = None,
        part: GeminiParts | None = None,
        finish_reason: str | None = None,
        message_id: str | None = None,
        usage: GeminiUsage | None = None,
        safety_rating: SafetyRatings | None = None,
        delay: float = 0,
    ) -> RegisteredStub:
        return self.reply(
            text=text,
            tool_call=tool_call,
            part=part,
            finish_reason=finish_reason,
            message_id=message_id,
            usage=usage,
            safety_rating=safety_rating,
            delay=delay,
        )

    @overload
    def reply_stream(
        self,
        chunks: Sequence[str],
        *,
        tool_call: ToolCalls | None = None,
        part: GeminiParts | None = None,
        finish_reason: str | None = None,
        message_id: str | None = None,
        usage: GeminiUsage | None = None,
        safety_rating: SafetyRatings | None = None,
        delay: float = 0,
        chunk_delay: float = 0,
    ) -> RegisteredStub:
        """The final frame carries the finish reason, any function calls and any parts."""

    @overload
    def reply_stream(
        self,
        chunks: Sequence[Never],
        *,
        block_reason: str,
        finish_reason: str | None = None,
        message_id: str | None = None,
        usage: GeminiUsage | None = None,
        safety_rating: SafetyRatings | None = None,
        delay: float = 0,
        chunk_delay: float = 0,
    ) -> RegisteredStub:
        """A blocked prompt of `streamGenerateContent`: `reply_stream([], block_reason=...)`."""

    def reply_stream(
        self,
        chunks: Sequence[str],
        *,
        tool_call: ToolCalls | None = None,
        part: GeminiParts | None = None,
        block_reason: str | None = None,
        finish_reason: str | None = None,
        message_id: str | None = None,
        usage: GeminiUsage | None = None,
        safety_rating: SafetyRatings | None = None,
        delay: float = 0,
        chunk_delay: float = 0,
    ) -> RegisteredStub:
        _require_unblocked(block_reason, chunks=chunks or None, tool_call=tool_call, part=part)
        fields = given(
            chunks=items_of(chunks, "chunks"),
            blockReason=block_reason,
            finishReason=finish_reason,
            messageId=message_id,
        )
        return self._content(True, fields, tool_call, part, usage, safety_rating, delay=delay, chunk_delay=chunk_delay)

    def _content(
        self,
        stream: bool,
        fields: dict[str, JsonValue],
        tool_call: ToolCalls | None,
        part: GeminiParts | None,
        usage: GeminiUsage | None,
        safety_rating: SafetyRatings | None,
        *,
        delay: float,
        chunk_delay: float | None = None,
    ) -> RegisteredStub:
        counts = cast("dict[str, int]", dict(usage or {}))
        for name, count in counts.items():
            require_count(count, name)
        parts = many(part, Mapping, "part")
        ratings = many(safety_rating, SafetyRating, "safety_rating")
        fields |= given(
            model=self._model_name,
            toolCalls=tool_calls_of(tool_call),
            parts=None if parts is None else [dict(p) for p in parts],
            safetyRatings=None if ratings is None else [asdict(r) for r in ratings],
            usage=cast("JsonValue", counts) if usage is not None else None,
        )
        path, regex = self._route("streamGenerateContent" if stream else "generateContent")
        kind = f"{self._kind}.stream" if stream else self._kind
        return self._answer(kind, fields, delay=delay, chunk_delay=chunk_delay, path=path, path_is_regex=regex)


def _require_unblocked(block_reason: str | None, **content: object) -> None:
    if block_reason is not None and any(value is not None for value in content.values()):
        raise ValueError("a blocked prompt has no content: block_reason excludes " + ", ".join(content))


class GeminiEmbedStub(_GeminiModel):
    """Gemini embeddings: one stub for `embedContent`, `batchEmbedContents` and Vertex AI `predict`."""

    _verbs = "(embedContent|batchEmbedContents|predict)"

    def task_type(self, value: str) -> Self:
        """E.g. `RETRIEVAL_QUERY`."""
        return self._only("/**/{taskType,task_type}", value)

    def output_dimensionality(self, value: int) -> Self:
        require_int(value, "output_dimensionality")
        return self._only("/**/outputDimensionality", value)

    def input_contains(self, text: str) -> Self:
        """Some input contains `text`."""
        return self.body("/**/{parts,instances}/*/{text,content}", Match.contains(text))

    def reply_embeddings(self, first: Sequence[float], *rest: Sequence[float], delay: float = 0) -> RegisteredStub:
        """One vector per input, in order."""
        path, regex = self._route("")
        fields: dict[str, JsonValue] = {"embeddings": vectors_of((first, *rest))}
        return self._answer("gemini.embed", fields, delay=delay, path=path, path_is_regex=regex)


class GeminiCountTokensStub(_GeminiModel):
    """Gemini `countTokens`."""

    _verbs = "countTokens"

    def reply(self, total_tokens: int, *, cached: int | None = None, delay: float = 0) -> RegisteredStub:
        require_count(total_tokens, "total_tokens")
        if cached is not None:
            require_count(cached, "cached")
        body = json.dumps(given(totalTokens=total_tokens, cachedContentTokenCount=cached), separators=(",", ":"))
        path, regex = self._route("countTokens")
        return self._answer("raw", {"body": body}, delay=delay, path=path, path_is_regex=regex)


class Gemini:
    """The Gemini endpoints, `mokksy.gemini`: the Developer API, or Vertex AI after `vertex`.

    `api_version` is the SDK's, `v1` by default, or `v1beta1` on Vertex AI.
    """

    def __init__(self, admin: StubAdmin, *, resource: str = "", api_version: str = "v1") -> None:
        self._admin = admin
        self._resource = resource
        self._api_version = api_version

    def vertex(self, project: str, location: str) -> Self:
        resource = f"/projects/{project}/locations/{location}/publishers/google"
        return type(self)(self._admin, resource=resource, api_version="v1beta1")

    def generate_content(self, *, api_version: str | None = None) -> GeminiStub:
        return GeminiStub(self._admin, self._models(api_version))

    def embed_content(self, *, api_version: str | None = None) -> GeminiEmbedStub:
        return GeminiEmbedStub(self._admin, self._models(api_version))

    def count_tokens(self, *, api_version: str | None = None) -> GeminiCountTokensStub:
        return GeminiCountTokensStub(self._admin, self._models(api_version))

    def _models(self, api_version: str | None) -> str:
        """The route up to the model name."""
        return f"/{api_version or self._api_version}{self._resource}/models/"
