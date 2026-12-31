import json
from collections.abc import Callable
from pathlib import Path
from typing import Any

import pytest
from fake_admin import FakeAdmin

from mokksy._a2a import A2AStub
from mokksy._anthropic import Anthropic, AnthropicMessagesStub
from mokksy._chat import ChatApi
from mokksy._errors import MokksyError
from mokksy._gemini import Gemini
from mokksy._mcp import McpStub
from mokksy._ollama import Ollama
from mokksy._openai import ModerationStub, OpenAI, OpenAIChatStub
from mokksy._streams import Framing, StreamScript, StreamStub
from mokksy._stub import HttpStub, RegisteredStub, StubAdmin

FIXTURES = Path(__file__).parents[2] / "rust/crates/mokksy-client/fixtures"

BUILDERS: dict[str, Callable[[StubAdmin], RegisteredStub]] = {
    "openai-chat-text": lambda a: OpenAIChatStub(a, "/v1/chat/completions").model("gpt-6-luna").reply_text("Hello"),
    "openai-chat-stream": lambda a: (
        OpenAIChatStub(a, "/v1/chat/completions").model("gpt-6-luna").reply_stream(["Hel", "lo"])
    ),
    "openai-chat-error-429": lambda a: (
        OpenAIChatStub(a, "/v1/chat/completions")
        .model("gpt-6-luna")
        .reply_error(429, '{"error":{"message":"rate limited"}}')
    ),
    "anthropic-text": lambda a: AnthropicMessagesStub(a, "/v1/messages").model("claude-sonnet-4-5").reply_text("Hello"),
    "mcp-tool-text": lambda a: McpStub(a, "/mcp").method("tools/call").tool_name("echo").reply_tool_text("pong"),
    "a2a-result": lambda a: (
        A2AStub(a, "/a2a")
        .method("SendMessage")
        .reply_result({"message": {"role": "ROLE_AGENT", "parts": [{"text": "hi"}]}})
    ),
    "ollama-chat-stream": lambda a: Ollama(a).chat().model("llama3.2").reply_stream(["Hel", "lo"]),
    "gemini-generate-text": lambda a: Gemini(a).generate("gemini-2.0-flash").reply_text("Hello"),
    "http-get-raw": lambda a: HttpStub(a, "GET", "/hello").reply_text("hello"),
}


# PENDING: the new client API fixtures, skipped until this client is reshaped; then build them and delete this set.
PENDING = {
    "openai-chat-once-error",
    "openai-chat-tool-call",
    "http-post-json",
    "http-body-matchers",
    "stream-script",
}


def test_every_fixture_has_a_builder() -> None:
    # [CLIENT-66]
    assert {p.stem for p in FIXTURES.glob("*.json")} == set(BUILDERS) | PENDING


@pytest.mark.parametrize("name", sorted(BUILDERS))
def test_stub_payload_is_the_golden_fixture(name: str, fake_registry: FakeAdmin) -> None:
    # [CLIENT-66]
    BUILDERS[name](fake_registry)
    assert fake_registry.registered == [json.loads((FIXTURES / f"{name}.json").read_text())]


def payloads(admin: FakeAdmin) -> list[Any]:
    """The registered payloads as plain JSON, for indexing in assertions."""
    return json.loads(json.dumps(admin.registered))


def test_stream_and_moderation_defaults(fake_registry: FakeAdmin) -> None:
    # [CLIENT-66, SRV-144]
    StreamStub(fake_registry, "/s").reply_script(StreamScript())
    StreamStub(fake_registry, "/s").reply_live()
    StreamStub(fake_registry, "/s").framing(Framing.RAW).reply_live()
    ModerationStub(fake_registry, "/v1/moderations").reply_flagged(False)
    ModerationStub(fake_registry, "/v1/moderations").reply_flagged(True)
    assert [s["reply"] for s in payloads(fake_registry)] == [
        {"kind": "stream", "steps": []},
        {"kind": "live"},
        {"kind": "live", "framing": "raw"},
        {"kind": "openai.moderation", "categories": []},
        {"kind": "openai.moderation", "categories": [], "flagged": True},
    ]


CHAT_BUILDERS: dict[str, Callable[[StubAdmin], ChatApi]] = {
    "openai.chat": lambda a: OpenAI(a).chat().temperature(0.5).top_p(0.9),
    "openai.responses": lambda a: OpenAI(a).responses().temperature(0.5).top_p(0.9),
    "anthropic.messages": lambda a: Anthropic(a).messages().temperature(0.5).top_p(0.9),
    "gemini.generate": lambda a: Gemini(a).generate("m").temperature(0.5).top_p(0.9),
    "ollama.chat": lambda a: Ollama(a).chat().temperature(0.5).top_p(0.9),
}


# The request fields of the matchers: temperature, top_p, max_output_tokens, user message, system message, tool result.
MATCH_PATHS = {
    "openai.chat": [
        "/temperature",
        "/top_p",
        "/max_completion_tokens",
        "/messages/[role=user]/content",
        "/messages/[role=system]/content",
        "/messages/[role=tool]/content",
    ],
    "openai.responses": [
        "/temperature",
        "/top_p",
        "/max_output_tokens",
        "/input",
        "/instructions",
        "/input/[type=function_call_output]/output",
    ],
    "anthropic.messages": [
        "/temperature",
        "/top_p",
        "/max_tokens",
        "/messages/[role=user]/content",
        "/system",
        "/messages/*/content/[type=tool_result]/content",
    ],
    "gemini.generate": [
        "/generationConfig/temperature",
        "/generationConfig/topP",
        "/generationConfig/maxOutputTokens",
        "/contents/[role=user]/parts",
        "/systemInstruction",
        "/contents/*/parts/*/functionResponse/response",
    ],
    "ollama.chat": [
        "/options/temperature",
        "/options/top_p",
        "/options/num_predict",
        "/messages/[role=user]/content",
        "/messages/[role=system]/content",
        "/messages/[role=tool]/content",
    ],
}


@pytest.mark.parametrize("kind", CHAT_BUILDERS)
def test_common_chat_api(kind: str, fake_registry: FakeAdmin) -> None:
    # [CLIENT-68, CLIENT-24, SRV-85]
    chat = (
        CHAT_BUILDERS[kind](fake_registry)
        .max_output_tokens(7)
        .user_message_contains("weather")
        .system_message_contains("brief")
        .tool_result_contains("sunny")
        .delay_between_chunks(0.005)
        .tool_call("weather", {"city": "Tallinn"}, id="call-1")
        .tool_call("time")
    )
    chat.reply_tool_calls()
    chat.reply_text("Checking")
    chat.reply_stream(["Checking"])

    replies = [s["reply"] for s in payloads(fake_registry)]
    assert [(r["kind"], r.get("text"), r.get("chunks")) for r in replies] == [
        (kind, None, None),
        (kind, "Checking", None),
        (f"{kind}.stream", None, ["Checking"]),
    ]
    for reply in replies:
        assert reply["toolCalls"] == [
            {"name": "weather", "arguments": {"city": "Tallinn"}, "id": "call-1"},
            {"name": "time", "arguments": {}},
        ]
    assert replies[2]["chunkDelayMs"] == 5
    conditions: list[dict[str, Any]] = [
        {"near": 0.5},
        {"near": 0.9},
        {"equals": 7},
        {"contains": "weather"},
        {"contains": "brief"},
        {"contains": "sunny"},
    ]
    expected = [{"path": path, **condition} for path, condition in zip(MATCH_PATHS[kind], conditions, strict=True)]
    for stub in payloads(fake_registry):
        assert stub["match"][:6] == expected


@pytest.mark.parametrize("kind", CHAT_BUILDERS)
def test_reply_tool_calls_without_tool_calls_fails(kind: str, fake_registry: FakeAdmin) -> None:
    # [CLIENT-24]
    with pytest.raises(MokksyError, match="tool_call"):
        CHAT_BUILDERS[kind](fake_registry).reply_tool_calls()
    assert fake_registry.registered == []
