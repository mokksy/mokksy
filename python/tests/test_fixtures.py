import json
from collections.abc import Callable
from pathlib import Path
from typing import Any

import pytest
from fake_admin import FakeAdmin

from mokksy._a2a import A2AStub
from mokksy._anthropic import AnthropicMessagesStub
from mokksy._gemini import Gemini
from mokksy._mcp import McpStub
from mokksy._ollama import Ollama
from mokksy._openai import ModerationStub, OpenAIChatStub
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


def test_every_fixture_has_a_builder() -> None:
    # [CLIENT-66]
    assert {p.stem for p in FIXTURES.glob("*.json")} == set(BUILDERS)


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
    assert [s["respond"] for s in payloads(fake_registry)] == [
        {"kind": "stream", "steps": []},
        {"kind": "live"},
        {"kind": "live", "framing": "raw"},
        {"kind": "openai.moderation", "categories": []},
        {"kind": "openai.moderation", "categories": [], "flagged": True},
    ]


def test_ollama_tool_call_id(fake_registry: FakeAdmin) -> None:
    # [CLIENT-24, SRV-85]
    Ollama(fake_registry).chat().tool_call("weather", {"city": "Tallinn"}, id="call-1").reply_tool_calls()
    assert payloads(fake_registry)[0]["respond"]["toolCalls"] == [
        {"name": "weather", "arguments": {"city": "Tallinn"}, "id": "call-1"}
    ]
