import json
from collections.abc import Mapping, Sequence
from typing import Self, TypedDict, cast

from mokksy._chat import ChatApi, ToolCalls
from mokksy._errors import MokksyError
from mokksy._json import JsonValue
from mokksy._stub import RegisteredStub, Stub, StubAdmin, raw_fields

GeminiPart = Mapping[str, JsonValue]
"""A Gemini `Part`, sent as given, e.g. `{"inlineData": {"mimeType": ..., "data": ...}}`."""


class GeminiUsage(TypedDict, total=False):
    """`usageMetadata` fields that replace the computed counts; the total is recomputed unless set."""

    promptTokenCount: int
    candidatesTokenCount: int
    cachedContentTokenCount: int
    thoughtsTokenCount: int
    toolUsePromptTokenCount: int
    totalTokenCount: int


class GeminiStub(ToolCalls, Stub, ChatApi):
    """Gemini `generateContent`, `streamGenerateContent` and `countTokens`; the model is part of the path."""

    def __init__(self, admin: StubAdmin, path: str, model: str) -> None:
        ToolCalls.__init__(self)
        Stub.__init__(self, admin, "POST", path)
        self._model = model
        self._finish: str | None = None
        self._usage: GeminiUsage | None = None
        self._ratings: list[JsonValue] = []
        self._parts: list[JsonValue] = []

    def temperature(self, value: float) -> Self:
        return self.match_near("/generationConfig/temperature", value)

    def top_p(self, value: float) -> Self:
        return self.match_near("/generationConfig/topP", value)

    def top_k(self, value: float) -> Self:
        return self.match_near("/generationConfig/topK", value)

    def seed(self, value: int) -> Self:
        return self.match_equals("/generationConfig/seed", value)

    def max_output_tokens(self, value: int) -> Self:
        return self.match_equals("/generationConfig/maxOutputTokens", value)

    def system_message_contains(self, text: str) -> Self:
        return self.match_contains("/systemInstruction", text)

    def user_message_contains(self, text: str) -> Self:
        return self.match_contains("/contents/[role=user]/parts", text)

    def tool_result(self, name: str) -> Self:
        """The history holds a result of the function `name`. It stays there on later turns, so consider `once()`."""
        return self.match_equals("/contents/*/parts/*/functionResponse/name", name)

    def tool_result_contains(self, text: str) -> Self:
        """The history holds a function result containing `text`."""
        return self.match_contains("/contents/*/parts/*/functionResponse/response", text)

    def finish_reason(self, value: str) -> Self:
        """`STOP` by default; any other `FinishReason` name, e.g. `MAX_TOKENS`."""
        self._finish = value
        return self

    def usage(self, usage: GeminiUsage) -> Self:
        self._usage = usage
        return self

    def safety_rating(self, category: str, probability: str) -> Self:
        """Adds a `SafetyRating` to the candidate, or to `promptFeedback` of a blocked prompt."""
        self._ratings.append({"category": category, "probability": probability})
        return self

    def part(self, part: GeminiPart) -> Self:
        """Adds a raw `Part` object, sent before the text, e.g. `inlineData` or a `thoughtSignature`."""
        self._parts.append(dict(part))
        return self

    def reply_text(self, text: str) -> RegisteredStub:
        return self._generate({"text": text})

    def reply_tool_calls(self) -> RegisteredStub:
        """Replies with the calls added by `tool_call` and no text; raises [MokksyError] if there are none."""
        self._require_tool_calls()
        return self._generate({})

    def reply_parts(self) -> RegisteredStub:
        """Replies with the parts added by `part`; raises [MokksyError] if there are none."""
        if not self._parts:
            raise MokksyError("reply_parts() needs at least one part()")
        return self._generate({})

    def reply_blocked(self, block_reason: str) -> RegisteredStub:
        """Blocks the prompt: no candidates; `promptFeedback.blockReason` is set, e.g. `SAFETY`."""
        return self._generate({"blockReason": block_reason})

    def reply_token_count(self, total_tokens: int, *, cached: int | None = None) -> RegisteredStub:
        """Answers `countTokens`."""
        body = {"totalTokens": total_tokens}
        if cached is not None:
            body["cachedContentTokenCount"] = cached
        return self._reply("raw", {"body": json.dumps(body)}, path_suffix=":countTokens")

    def reply_stream(self, chunks: Sequence[str]) -> RegisteredStub:
        """The final frame carries the finish reason, any function calls and any parts."""
        return self._stream({"chunks": [*chunks]})

    def reply_blocked_stream(self, block_reason: str) -> RegisteredStub:
        """`reply_blocked` for `streamGenerateContent`."""
        return self._stream({"blockReason": block_reason})

    def reply_error(self, status: int, body: str, content_type: str = "application/json") -> RegisteredStub:
        """Answers `generateContent` and its stream; priority 1 wins against an equally specific reply."""
        fields = raw_fields(status, body, content_type)
        return self._reply("raw", fields, priority=1, path_suffix=":(generateContent|streamGenerateContent)")

    def _generate(self, fields: dict[str, JsonValue]) -> RegisteredStub:
        return self._reply("gemini.generate", fields | self._options(), path_suffix=":generateContent")

    def _stream(self, fields: dict[str, JsonValue]) -> RegisteredStub:
        return self._reply("gemini.generate.stream", fields | self._options(), path_suffix=":streamGenerateContent")

    def _options(self) -> dict[str, JsonValue]:
        options: dict[str, JsonValue] = {"model": self._model, **self._tool_call_fields()}
        if self._finish is not None:
            options["finishReason"] = self._finish
        if self._usage is not None:
            options["usage"] = cast("dict[str, JsonValue]", dict(self._usage))
        if self._parts:
            options["parts"] = [*self._parts]
        if self._ratings:
            options["safetyRatings"] = [*self._ratings]
        return options


_EMBED_ROUTES = ":(embedContent|batchEmbedContents|predict)"


class GeminiEmbedStub(Stub):
    """Gemini embeddings: one stub for `embedContent`, `batchEmbedContents` and Vertex AI `predict`."""

    def __init__(self, admin: StubAdmin, path: str) -> None:
        super().__init__(admin, "POST", path)

    def task_type(self, value: str) -> Self:
        """E.g. `RETRIEVAL_QUERY`."""
        return self.match_equals("/**/{taskType,task_type}", value)

    def output_dimensionality(self, value: int) -> Self:
        return self.match_equals("/**/outputDimensionality", value)

    def input_contains(self, text: str) -> Self:
        """Some input contains `text`."""
        return self.match_contains("/**/{parts,instances}/*/{text,content}", text)

    def reply_embeddings(self, first: Sequence[float], *rest: Sequence[float]) -> RegisteredStub:
        """One vector per input, in order."""
        fields: dict[str, JsonValue] = {"embeddings": [list(e) for e in (first, *rest)]}
        return self._reply("gemini.embed", fields, path_suffix=_EMBED_ROUTES)

    def reply_error(self, status: int, body: str, content_type: str = "application/json") -> RegisteredStub:
        """Priority 1 wins against an equally specific reply."""
        fields = raw_fields(status, body, content_type)
        return self._reply("raw", fields, priority=1, path_suffix=_EMBED_ROUTES)


class Gemini:
    """The Gemini endpoints of a client: `client.gemini.generate("gemini-2.0-flash")`.

    These are the Developer API routes; `vertex()` returns the same group for Vertex AI.
    """

    def __init__(self, admin: StubAdmin, *, resource: str = "", api_version: str = "v1") -> None:
        self._admin = admin
        self._resource = resource
        self._api_version = api_version

    def vertex(self, project: str, location: str) -> "Gemini":
        """Vertex AI routes; their `api_version` is `v1beta1` by default, like the SDK's."""
        resource = f"/projects/{project}/locations/{location}/publishers/google"
        return Gemini(self._admin, resource=resource, api_version="v1beta1")

    def generate(self, model: str, *, api_version: str | None = None) -> GeminiStub:
        """Stubs for `model`; `api_version` is the SDK's."""
        return GeminiStub(self._admin, self._path(model, api_version), model)

    def embed(self, model: str, *, api_version: str | None = None) -> GeminiEmbedStub:
        """Embedding stubs for `model`."""
        return GeminiEmbedStub(self._admin, self._path(model, api_version))

    def _path(self, model: str, api_version: str | None) -> str:
        return f"/{api_version or self._api_version}{self._resource}/models/{model}"
