from collections.abc import Mapping, Sequence
from typing import NotRequired, Self, TypedDict

from mokksy._json import JsonValue
from mokksy._stub import RegisteredStub, Stub, StubAdmin


class GeminiFunctionCall(TypedDict):
    name: str
    args: NotRequired[Mapping[str, JsonValue]]


def _wire(calls: Sequence[GeminiFunctionCall]) -> list[JsonValue]:
    return [{"name": c["name"], "arguments": dict(c["args"])} if "args" in c else {"name": c["name"]} for c in calls]


class GeminiStub(Stub):
    """Gemini `generateContent` and `streamGenerateContent`; the model is part of the path."""

    def __init__(self, admin: StubAdmin, path: str, model: str) -> None:
        super().__init__(admin, "POST", path)
        self._model = model
        self._finish: str | None = None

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

    def finish_reason(self, value: str) -> Self:
        """`STOP` by default; any other `FinishReason` name, e.g. `MAX_TOKENS`."""
        self._finish = value
        return self

    def reply_text(self, text: str, *, function_calls: Sequence[GeminiFunctionCall] | None = None) -> RegisteredStub:
        return self._reply_generate("gemini.generate", {"text": text}, function_calls, ":generateContent")

    def reply_function_calls(self, first: GeminiFunctionCall, *rest: GeminiFunctionCall) -> RegisteredStub:
        """Replies with one or more function calls."""
        return self._reply_generate("gemini.generate", {}, [first, *rest], ":generateContent")

    def reply_stream(
        self, chunks: Sequence[str], *, function_calls: Sequence[GeminiFunctionCall] | None = None
    ) -> RegisteredStub:
        """The final frame carries the finish reason and any function calls."""
        return self._reply_generate(
            "gemini.generate.stream", {"chunks": [*chunks]}, function_calls, ":streamGenerateContent"
        )

    def reply_error(self, status: int, body: str, content_type: str = "application/json") -> RegisteredStub:
        """Answers `generateContent`; priority 1 wins against an equally specific reply."""
        fields: dict[str, JsonValue] = {"status": status, "body": body, "contentType": content_type}
        return self._reply("raw", fields, priority=1, path_suffix=":generateContent")

    def _reply_generate(
        self,
        kind: str,
        fields: dict[str, JsonValue],
        function_calls: Sequence[GeminiFunctionCall] | None,
        path_suffix: str,
    ) -> RegisteredStub:
        fields = fields | {"model": self._model}
        if function_calls is not None:
            fields["toolCalls"] = _wire(function_calls)
        if self._finish is not None:
            fields["finishReason"] = self._finish
        return self._reply(kind, fields, path_suffix=path_suffix)


class Gemini:
    """The Gemini Developer API endpoints of a client: `client.gemini.generate("gemini-2.0-flash")`."""

    def __init__(self, admin: StubAdmin) -> None:
        self._admin = admin

    def generate(self, model: str, *, api_version: str = "v1beta") -> GeminiStub:
        """Stubs for `model`; `api_version` is the SDK's, `v1beta` by default."""
        return GeminiStub(self._admin, f"/{api_version}/models/{model}", model)
