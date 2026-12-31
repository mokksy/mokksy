import json
from collections.abc import Callable
from pathlib import Path
from typing import Any

import pytest
from fake_admin import FakeAdmin, payloads

from mokksy import ChatApi, Match, ModerationCategory, Mokksy, OpenAIChatStub, RegisteredStub, StreamScript, ToolCall

FIXTURES = Path(__file__).parents[2] / "rust/crates/mokksy-client/fixtures"


def client(admin: FakeAdmin) -> Mokksy:
    """A client whose stubs register with `admin` instead of a server."""
    mokksy = Mokksy("http://mokksy.invalid")
    mokksy.register = admin.register  # type: ignore[method-assign]
    return mokksy


def tallinn(m: Mokksy) -> OpenAIChatStub:
    return m.openai.chat().model("gpt-4o").user_message_contains("Tallinn")


BUILDERS: dict[str, Callable[[Mokksy], RegisteredStub]] = {
    "openai-chat-text": lambda m: m.openai.chat().model("gpt-6-luna").reply_text("Hello"),
    "openai-chat-stream": lambda m: m.openai.chat().model("gpt-6-luna").reply_stream(["Hel", "lo"]),
    "anthropic-text": lambda m: m.anthropic.messages().model("claude-sonnet-4-5").reply_text("Hello"),
    "mcp-tool-text": lambda m: m.mcp().method("tools/call").tool_name("echo").reply_tool_text("pong"),
    "a2a-result": lambda m: (
        m.a2a("/a2a").method("SendMessage").reply_result({"message": {"role": "ROLE_AGENT", "parts": [{"text": "hi"}]}})
    ),
    "ollama-chat-stream": lambda m: m.ollama.chat().model("llama3.2").reply_stream(["Hel", "lo"]),
    "gemini-generate-text": lambda m: m.gemini.generate_content().model("gemini-2.0-flash").reply_text("Hello"),
    "http-get-raw": lambda m: m.get("/hello").reply_text("hello"),
    "openai-chat-once-error": lambda m: tallinn(m).once().reply_error(429, message="Slow down", retry_after=1),
    "openai-chat-tool-call": lambda m: (
        m.openai.chat()
        .model("gpt-4o")
        .user_message_contains("weather")
        .reply(tool_call=ToolCall("get_weather", {"city": "Tallinn"}))
    ),
    "http-post-json": lambda m: m.post("/payments").reply_json({"id": "pay_1", "status": "pending"}, status=201),
    "http-body-matchers": lambda m: (
        m.post("/orders")
        .named("urgent order")
        .priority(2)
        .header("x-tenant", "t-1")
        .query("dryRun", "true")
        .body_contains("urgent")
        .body("/customerId", 123)
        .body("/note", Match.contains("urgent"))
        .body("/reference", Match.matches("ord-[0-9]+"))
        .body("/total", Match.near(9.99))
        .body("/rate", Match.near(0.5, 0.01))
        .reply_status(204)
    ),
    "stream-script": lambda m: m.stream("/events").reply_script(
        StreamScript(chunk_delay=0.005)
        .send("Hel")
        .send({"delta": "lo"}, delay=0.01, event="delta")
        .error("upstream failed")
        .abort()
    ),
}

# the `raw` error of the clients not yet reshaped; this one sends `openai.error`, see openai-chat-once-error
SKIPPED = {"openai-chat-error-429"}


def test_every_fixture_has_a_builder() -> None:
    # [CLIENT-66]
    assert {p.stem for p in FIXTURES.glob("*.json")} == set(BUILDERS) | SKIPPED


@pytest.mark.parametrize("name", sorted(BUILDERS))
def test_stub_payload_is_the_golden_fixture(name: str, fake_registry: FakeAdmin) -> None:
    # [CLIENT-66]
    # [CLIENT-97, CLIENT-100, CLIENT-106]
    BUILDERS[name](client(fake_registry))
    assert fake_registry.registered == [json.loads((FIXTURES / f"{name}.json").read_text())]


def test_stream_and_moderation_defaults(fake_registry: FakeAdmin) -> None:
    # [CLIENT-66, SRV-144]
    mokksy = client(fake_registry)
    mokksy.stream("/s").reply_script(StreamScript())
    mokksy.stream("/s").reply_live()
    mokksy.stream("/s").framing("raw").reply_live()
    mokksy.openai.moderations().reply(flagged=False)
    mokksy.openai.moderations().reply(flagged=True, category=ModerationCategory("violence", 0.5))
    assert [s["reply"] for s in payloads(fake_registry)] == [
        {"kind": "stream", "steps": []},
        {"kind": "live"},
        {"kind": "live", "framing": "raw"},
        {"kind": "openai.moderation", "categories": []},
        {"kind": "openai.moderation", "categories": [{"name": "violence", "score": 0.5}], "flagged": True},
    ]


CHAT_BUILDERS: dict[str, Callable[[Mokksy], ChatApi]] = {
    "openai.chat": lambda m: m.openai.chat().temperature(0.5).top_p(0.9),
    "openai.responses": lambda m: m.openai.responses().temperature(0.5).top_p(0.9),
    "anthropic.messages": lambda m: m.anthropic.messages().temperature(0.5).top_p(0.9),
    "gemini.generate": lambda m: m.gemini.generate_content().temperature(0.5).top_p(0.9),
    "ollama.chat": lambda m: m.ollama.chat().temperature(0.5).top_p(0.9),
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
    # [CLIENT-68, CLIENT-24, SRV-85, CLIENT-101]
    chat = (
        CHAT_BUILDERS[kind](client(fake_registry))
        .max_output_tokens(7)
        .user_message_contains("weather")
        .system_message_contains("brief")
        .tool_result_contains("sunny")
    )
    calls = (ToolCall("weather", {"city": "Tallinn"}, id="call-1"), ToolCall("time"))
    chat.reply(tool_call=calls)
    chat.reply_text("Checking", tool_call=calls)
    chat.reply_stream(["Checking"], tool_call=calls, chunk_delay=0.005)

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
