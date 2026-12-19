import json
from collections.abc import Mapping, Sequence
from typing import NotRequired, Self, TypedDict

from mokksy._errors import MokksyError
from mokksy._json import JsonValue
from mokksy._stub import RegisteredStub, Stub, StubAdmin, raw_fields

GeminiPart = Mapping[str, JsonValue]
"""A Gemini `Part`, sent as given, e.g. `{"inlineData": {"mimeType": ..., "data": ...}}`."""


class GeminiFunctionCall(TypedDict):
    name: str
    args: NotRequired[Mapping[str, JsonValue]]


class GeminiUsage(TypedDict, total=False):
    """`usageMetadata` fields that replace the computed counts; the total is recomputed unless set."""

    promptTokenCount: int
    candidatesTokenCount: int
    cachedContentTokenCount: int
    thoughtsTokenCount: int
    toolUsePromptTokenCount: int
    totalTokenCount: int


def _wire(calls: Sequence[GeminiFunctionCall]) -> list[JsonValue]:
    return [{"name": c["name"], "arguments": dict(c["args"])} if "args" in c else {"name": c["name"]} for c in calls]


def _content(
    function_calls: Sequence[GeminiFunctionCall] | None, parts: Sequence[GeminiPart] | None
) -> dict[str, JsonValue]:
    fields: dict[str, JsonValue] = {}
    if function_calls is not None:
        fields["toolCalls"] = _wire(function_calls)
    if parts is not None:
        fields["parts"] = [dict(p) for p in parts]
    return fields


class GeminiStub(Stub):
    """Gemini `generateContent`, `streamGenerateContent` and `countTokens`; the model is part of the path."""

    def __init__(self, admin: StubAdmin, path: str, model: str) -> None:
        super().__init__(admin, "POST", path)
        self._model = model
        self._finish: str | None = None
        self._usage: GeminiUsage | None = None
        self._ratings: list[JsonValue] = []
        self._tool_calls: list[JsonValue] = []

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

    def reply_text(
        self,
        text: str,
        *,
        function_calls: Sequence[GeminiFunctionCall] | None = None,
        parts: Sequence[GeminiPart] | None = None,
    ) -> RegisteredStub:
        return self._generate({"text": text} | _content(function_calls, parts))

    def tool_call(self, name: str, arguments: Mapping[str, JsonValue] | None = None, *, id: str | None = None) -> Self:
        """Adds a function call to the reply."""
        call: dict[str, JsonValue] = {"name": name, "arguments": dict(arguments or {})}
        if id is not None:
            call["id"] = id
        self._tool_calls.append(call)
        return self

    def reply_tool_calls(self) -> RegisteredStub:
        """Replies with the calls added by `tool_call` and no text; raises [MokksyError] if there are none."""
        if not self._tool_calls:
            raise MokksyError("reply_tool_calls() needs at least one tool_call()")
        return self._generate({})

    def reply_function_calls(self, first: GeminiFunctionCall, *rest: GeminiFunctionCall) -> RegisteredStub:
        """Replies with one or more function calls."""
        return self._generate(_content([first, *rest], None))

    def reply_parts(self, first: GeminiPart, *rest: GeminiPart) -> RegisteredStub:
        """Replies with raw `Part` objects."""
        return self._generate(_content(None, [first, *rest]))

    def reply_blocked(self, block_reason: str) -> RegisteredStub:
        """Blocks the prompt: no candidates, only `promptFeedback.blockReason`, e.g. `SAFETY`."""
        return self._generate({"blockReason": block_reason})

    def reply_token_count(self, total_tokens: int, *, cached: int | None = None) -> RegisteredStub:
        """Answers `countTokens`."""
        body = {"totalTokens": total_tokens}
        if cached is not None:
            body["cachedContentTokenCount"] = cached
        return self._reply("raw", {"body": json.dumps(body)}, path_suffix=":countTokens")

    def reply_stream(
        self,
        chunks: Sequence[str],
        *,
        function_calls: Sequence[GeminiFunctionCall] | None = None,
        parts: Sequence[GeminiPart] | None = None,
    ) -> RegisteredStub:
        """The final frame carries the finish reason, any function calls and any parts."""
        fields: dict[str, JsonValue] = {"chunks": [*chunks]}
        return self._stream(fields | _content(function_calls, parts))

    def reply_blocked_stream(self, block_reason: str) -> RegisteredStub:
        """`reply_blocked` for `streamGenerateContent`."""
        return self._stream({"blockReason": block_reason})

    def reply_error(self, status: int, body: str, content_type: str = "application/json") -> RegisteredStub:
        """Answers `generateContent` and its stream; priority 1 wins against an equally specific reply."""
        self._suffix_is_regex = True  # only this reply: an exact path ranks above a regex one
        try:
            fields = raw_fields(status, body, content_type)
            return self._reply("raw", fields, priority=1, path_suffix=":(generateContent|streamGenerateContent)")
        finally:
            self._suffix_is_regex = False

    def _generate(self, fields: dict[str, JsonValue]) -> RegisteredStub:
        return self._reply("gemini.generate", self._with_options(fields), path_suffix=":generateContent")

    def _stream(self, fields: dict[str, JsonValue]) -> RegisteredStub:
        return self._reply("gemini.generate.stream", self._with_options(fields), path_suffix=":streamGenerateContent")

    def _with_options(self, fields: dict[str, JsonValue]) -> dict[str, JsonValue]:
        """`fields` plus what every reply of the builder carries; `tool_call` calls go before those of the reply."""
        explicit = fields.get("toolCalls")
        calls = [*self._tool_calls, *(explicit if isinstance(explicit, list) else [])]
        merged: dict[str, JsonValue] = {**fields, **self._options()}
        if calls:
            merged["toolCalls"] = calls
        return merged

    def _options(self) -> dict[str, JsonValue]:
        options: dict[str, JsonValue] = {"model": self._model}
        if self._finish is not None:
            options["finishReason"] = self._finish
        if self._usage is not None:
            options["usage"] = {key: value for key, value in self._usage.items() if isinstance(value, int)}
        if self._ratings:
            options["safetyRatings"] = [*self._ratings]
        return options


_EMBED_ROUTES = ":(embedContent|batchEmbedContents|predict)"


class GeminiEmbedStub(Stub):
    """Gemini embeddings: one stub for `embedContent`, `batchEmbedContents` and Vertex AI `predict`."""

    _suffix_is_regex = True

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
