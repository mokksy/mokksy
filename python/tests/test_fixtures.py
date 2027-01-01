import json
from collections.abc import Callable
from pathlib import Path
from typing import Any

import pytest
from fake_admin import FakeAdmin, payloads

from mokksy import (
    ChatApi,
    Match,
    ModerationCategory,
    Mokksy,
    OpenAIChatStub,
    RegisteredStub,
    SseScript,
    StreamScript,
    ToolCall,
)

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
        StreamScript(chunk_delay=0.005).send("Hel").send({"delta": "lo"}, delay=0.01).error("upstream failed").abort()
    ),
    "gemini-count-tokens": lambda m: m.gemini.count_tokens().model("gemini-2.0-flash").reply(42, cached=7),
    "websocket-message": lambda m: (
        m.web_socket("/realtime").on_message().body("/type", "ping").reply(StreamScript().send({"type": "pong"}))
    ),
    "live-stream": lambda m: m.stream("/live").framing("ndjson").reply_live(),
    "sse-script": lambda m: m.sse("/events").reply_script(
        SseScript(chunk_delay=0.005)
        .comment("keep-alive")
        .send("Hel")
        .send({"delta": "lo"}, delay=0.01, event="delta", id="1", retry=3)
        .send_raw("data: cut")
        .error("upstream failed")
        .abort()
    ),
    "sse-live": lambda m: m.sse("/live").reply_live(),
    "openai-embeddings": lambda m: m.openai.embeddings().model("text-embedding-3-small").reply_embeddings([0.5, 0.25]),
    "openai-moderation": lambda m: m.openai.moderations().reply(
        flagged=True, category=ModerationCategory("violence", 0.5)
    ),
}


def test_every_fixture_has_a_builder() -> None:
    # [CLIENT-66]
    assert {p.stem for p in FIXTURES.glob("*.json")} == set(BUILDERS)


@pytest.mark.parametrize("name", sorted(BUILDERS))
def test_stub_payload_is_the_golden_fixture(name: str, fake_registry: FakeAdmin) -> None:
    # [CLIENT-66, CLIENT-117]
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
        {"kind": "live"},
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


def test_single_valued_shortcuts_replace_contains_and_body_add(fake_registry: FakeAdmin) -> None:
    # [CLIENT-68, CLIENT-93, CLIENT-123]
    mokksy = client(fake_registry)
    chat = mokksy.openai.chat().body("/model", "raw").model("a").temperature(0.1).top_p(0.2)
    chat = chat.max_output_tokens(1).seed(1).user_message_contains("x")
    chat = chat.model("b").temperature(0.3).top_p(0.4).max_output_tokens(2).seed(2).user_message_contains("y")
    chat.reply_text("ok")
    mokksy.anthropic.messages().top_k(1).user_id("u1").top_k(2).user_id("u2").reply_text("ok")
    mokksy.ollama.generate().top_k(1).seed(1).top_k(2).seed(2).reply_text("ok")
    embed = mokksy.gemini.embed_content().task_type("A").output_dimensionality(1)
    embed.task_type("B").output_dimensionality(2).reply_embeddings([1])
    mcp = mokksy.mcp().method("a").tool_name("t").resource_uri("r")
    mcp.method("b").prompt_name("p").resource_uri("s").reply_result(1)
    mokksy.a2a().method("a").method("b").reply_result(1)
    ollama = mokksy.ollama.chat().body("/model", "raw").model("a").temperature(0.1)
    ollama.model("b").temperature(0.2).reply_text("ok")
    embeddings = mokksy.openai.embeddings().model("a").input_contains("x")
    embeddings.model("b").input_contains("y").reply_embeddings([1])

    stubs: list[Any] = payloads(fake_registry)
    values = [
        [m.get("equals", m.get("near", m.get("contains"))) for m in s["match"] if m["path"] != "/stream"] for s in stubs
    ]
    assert values == [
        ["raw", "b", 0.3, 0.4, 2, 2, "x", "y"],
        [2, "u2"],
        [2, 2],
        ["B", 2],
        ["b", "p", "s"],
        ["b"],
        ["raw", "b", 0.2],
        ["b", "x", "y"],
    ]
    assert stubs[1]["match"][1]["path"] == "/metadata/user_id"
