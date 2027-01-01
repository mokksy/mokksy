"""The client API against the real server; see `test_fixtures.py` for the payloads."""

import logging
from collections.abc import Callable, Sequence
from typing import Any

import httpx
import pytest
from fake_admin import FakeAdmin, payloads
from raw_http import post

from mokksy import (
    EventQuery,
    Gemini,
    Match,
    ModerationCategory,
    Mokksy,
    MokksyError,
    MokksyScope,
    SseScript,
    StreamScript,
    ToolCall,
    WebSocketStub,
)


class Surface(MokksyScope):
    """The builders and `agent_card` over a fake registry, without a server."""

    def __init__(self, admin: FakeAdmin) -> None:
        super().__init__("http://mokksy.invalid")
        self.register = admin.register  # type: ignore[method-assign]


def status(mokksy: MokksyScope, path: str, body: dict[str, Any] | None = None) -> int:
    return post(mokksy, path, body or {}).status_code


def test_every_http_verb_has_its_own_stub_and_reply_verbs(mokksy: MokksyScope) -> None:
    # [CLIENT-26, CLIENT-95, CLIENT-100, CLIENT-104, CLIENT-106]
    for verb in ("get", "post", "put", "patch", "delete", "head", "options"):
        getattr(mokksy, verb)("/verb").reply_status(202, headers={"x-verb": verb})
        response = httpx.request(verb.upper(), f"{mokksy.base_url}/verb")
        assert (response.status_code, response.headers["x-verb"]) == (202, verb)
    mokksy.get("/text").reply_text("hi")
    mokksy.get("/json").reply_json("quoted")
    mokksy.get("/null").reply_json(None)
    mokksy.get("/raw").reply(body="<a/>", headers={"content-type": "application/xml"})
    mokksy.get("/down").reply_error(503, message="down", retry_after=2.5)
    mokksy.get("/broken").reply_error(500, json={"code": 7})

    def read(path: str) -> tuple[int, str, str, str | None]:
        r = httpx.get(mokksy.base_url + path)
        return r.status_code, r.headers["content-type"], r.text, r.headers.get("retry-after")

    assert read("/text") == (200, "text/plain", "hi", None)
    assert read("/json") == (200, "application/json", '"quoted"', None)
    assert read("/null") == (200, "application/json", "null", None)
    assert read("/raw") == (200, "application/xml", "<a/>", None)
    assert read("/down") == (503, "text/plain", "down", "3")
    assert read("/broken") == (500, "application/json", '{"code":7}', None)


def test_matchers_of_every_kind_hold_together(mokksy: MokksyScope) -> None:
    # [CLIENT-21, CLIENT-96, CLIENT-97, CLIENT-99]
    stub = (
        mokksy.post("/orders")
        .named("urgent")
        .body("/note", Match.contains("urg"))
        .body("/ref", Match.matches("o-[0-9]+"))
        .body("/total", Match.near(0.7))
        .body("/tags", ["a"])
        .query("dryRun", "true")
        .header("x-tenant", "t")
        .body_contains("urg")
        .reply_status(204)
    )
    body = {"note": "urgent", "ref": "o-1", "total": 0.699999988, "tags": ["a"]}
    tenant = {"x-tenant": "t"}
    url = f"{mokksy.base_url}/orders"

    assert httpx.post(url, json=body, headers=tenant).status_code == 404
    assert httpx.post(f"{url}?dryRun=true", json=body | {"ref": "o-1x"}, headers=tenant).status_code == 404
    assert httpx.post(f"{url}?dryRun=true", json=body, headers=tenant).status_code == 204
    assert stub.name == "urgent"


def test_priority_decides_between_equal_stubs_and_an_error_has_priority_1(mokksy: MokksyScope) -> None:
    # [CLIENT-99, CLIENT-105]
    mokksy.post("/a").reply_status(200)
    mokksy.post("/a").reply_error(500, message="m")
    mokksy.post("/b").reply_status(200)
    mokksy.post("/b").priority(0).reply_error(500, message="m")
    mokksy.post("/c").priority(2).reply_status(200)
    mokksy.post("/c").reply_error(500, message="m")

    assert [status(mokksy, p) for p in ("/a", "/b", "/c")] == [500, 200, 200]


def test_priority_replaces_only_the_number_of_an_error(mokksy: MokksyScope) -> None:
    # [CLIENT-105]
    def chat_status(model: str) -> int:
        return status(mokksy, "/v1/chat/completions", {"model": model, "messages": []})

    def chat(model: str):
        return mokksy.openai.chat().model(model)

    # a full tie goes to the stub registered first
    chat("error-first").priority(0).reply_error(500, message="m")
    chat("error-first").reply_text("ok")
    chat("reply-first").reply_text("ok")
    chat("reply-first").priority(0).reply_error(500, message="m")
    assert [chat_status("error-first"), chat_status("reply-first")] == [500, 200]
    # on Gemini the reply's exact path beats the error's regex path
    gemini = mokksy.gemini.generate_content().model("g")
    gemini.priority(0).reply_error(500, message="m")
    gemini.reply_text("ok")
    assert status(mokksy, "/v1/models/g:generateContent") == 200


@pytest.mark.parametrize(
    ("endpoint", "path", "body"),
    [
        ("openai", "/v1/chat/completions", {"error": {"message": "m", "type": "t", "param": None, "code": None}}),
        ("anthropic", "/v1/messages", {"type": "error", "error": {"type": "t", "message": "m"}}),
        ("gemini", "/v1/models/any:streamGenerateContent", {"error": {"code": 429, "message": "m", "status": "t"}}),
        ("ollama", "/api/chat", {"error": "m"}),
    ],
)
def test_a_provider_error_has_the_providers_body(
    mokksy: MokksyScope, endpoint: str, path: str, body: dict[str, Any]
) -> None:
    # [CLIENT-119, CLIENT-106]
    if endpoint == "ollama":
        mokksy.ollama.chat().reply_error(429, message="m", retry_after=0.5)
    else:
        stubs = {
            "openai": mokksy.openai.chat,
            "anthropic": mokksy.anthropic.messages,
            "gemini": mokksy.gemini.generate_content,
        }
        stubs[endpoint]().reply_error(429, message="m", type="t", retry_after=0.5)

    response = post(mokksy, path, {})

    assert (response.status_code, response.json()) == (429, body)
    assert response.headers["retry-after"] == "1"


def test_verify_at_least_and_never(mokksy: MokksyScope) -> None:
    # [CLIENT-107, CLIENT-34]
    stub = mokksy.post("/counted").reply_status(200)
    stub.verify_never()
    stub.verify_at_least(0)
    status(mokksy, "/counted")
    status(mokksy, "/counted")
    stub.verify(2)
    stub.verify_at_least(1)
    with pytest.raises(AssertionError, match=r"served 2 request\(s\), expected at least 3"):
        stub.verify_at_least(3)
    with pytest.raises(AssertionError, match=r"served 2 request\(s\), expected 0"):
        stub.verify_never()
    with pytest.raises(ValueError):
        stub.verify_at_least(-1)


def test_closing_a_scope_with_an_unfinished_stub_resets_it_then_names_the_line(mokksy_server: Mokksy) -> None:
    # [CLIENT-110]
    scope = mokksy_server.scope()
    stub = scope.post("/x").reply_status(200)
    scope.openai.chat().model("m")
    with pytest.raises(MokksyError, match=r"Unfinished stub.*\n  .*test_api\.py:\d+$"):
        scope.close()
    assert stub.remove() is False
    scope.close()


def test_a_with_block_fails_on_an_unfinished_stub_only_if_it_succeeded(
    mokksy_server: Mokksy, caplog: pytest.LogCaptureFixture
) -> None:
    # [CLIENT-111]
    with pytest.raises(MokksyError, match="Unfinished stub"), mokksy_server.scope() as scope:
        scope.get("/unfinished")
    with (
        caplog.at_level(logging.WARNING, "mokksy"),
        pytest.raises(KeyError),
        mokksy_server.scope() as scope,
    ):
        scope.get("/unfinished")
        raise KeyError("the test failed")
    assert "Unfinished stub" in caplog.text


REJECTED: list[tuple[type[Exception], Callable[[Any], object]]] = [
    (ValueError, lambda s: s.get("/x").reply_text("x", delay=-1)),
    (ValueError, lambda s: s.get("/x").reply_error(399, message="m")),
    (ValueError, lambda s: s.get("/x").reply_error(500)),
    (ValueError, lambda s: s.get("/x").reply_error(500, message="m", json={})),
    (ValueError, lambda s: s.get("/x").reply_error(500, message="m", retry_after=-1)),
    (ValueError, lambda s: s.get("/x").reply()),
    (ValueError, lambda s: s.get("/x").reply(status=204, body="x")),
    (ValueError, lambda s: s.get("/x").reply_json(float("nan"))),
    (ValueError, lambda s: s.openai.chat().reply()),
    (ValueError, lambda s: s.openai.chat().reply(tool_call=())),
    (ValueError, lambda s: s.openai.moderations().reply()),
    (ValueError, lambda s: s.openai.moderations().reply(category=())),
    (ValueError, lambda s: s.gemini.generate_content().reply(text="a", block_reason="SAFETY")),
    (ValueError, lambda s: s.gemini.generate_content().reply_stream(["a"], block_reason="SAFETY")),
    (ValueError, lambda s: s.gemini.generate_content().reply(part=())),
    (ValueError, lambda s: s.gemini.generate_content().reply_text("a", usage={"totalTokenCount": -1})),
    (ValueError, lambda s: s.gemini.count_tokens().reply(-1)),
    (TypeError, lambda s: s.gemini.count_tokens().reply(1.5)),
    (TypeError, lambda s: s.get("/x").priority(1.5)),
    (TypeError, lambda s: s.get("/x").priority(True)),
]


@pytest.mark.parametrize(("error", "reply"), REJECTED)
def test_a_rejected_reply_leaves_the_stub_unfinished(mokksy_server: Mokksy, error: type[Exception], reply: Any) -> None:
    # [CLIENT-109, CLIENT-110]
    scope = mokksy_server.scope()
    with pytest.raises(error):
        reply(scope)
    assert scope.stubs() == []
    with pytest.raises(MokksyError, match="Unfinished stub"):
        scope.close()


def test_a_builder_that_was_extended_or_answered_is_finished(mokksy_server: Mokksy) -> None:
    # [CLIENT-110, CLIENT-114]
    with mokksy_server.scope() as scope:
        prefix = scope.openai.chat().model("m")
        prefix.user_message_contains("a").reply_text("a")
        scope.web_socket("/ws").on_message().reply(StreamScript())
        scope.web_socket("/ws").reply_header("a", "b").on_open().reply(StreamScript())
        scope.stream("/s").framing("ndjson").reply_live()


def test_a_discarded_on_open_leaves_its_web_socket_stub_unfinished(mokksy_server: Mokksy) -> None:
    # [CLIENT-110, CLIENT-114]
    with pytest.raises(MokksyError, match="Unfinished stub"), mokksy_server.scope() as scope:
        scope.web_socket("/ws").on_open()


def test_a_scripted_stream_waits_between_its_steps(mokksy: MokksyScope) -> None:
    # [CLIENT-112, CLIENT-60]
    mokksy.sse("/script").reply_script(SseScript(chunk_delay=0.001).send("a").send("b"))

    assert post(mokksy, "/script", {}).text == "data: a\n\ndata: b\n\n"


def test_a_tool_call_reply_with_no_text(mokksy: MokksyScope) -> None:
    # [PY-51, CLIENT-101, CLIENT-24, CLIENT-120]
    mokksy.openai.chat().reply(tool_call=ToolCall("get_weather"))

    message = post(mokksy, "/v1/chat/completions", {"messages": []}).json()["choices"][0]["message"]

    assert message["tool_calls"][0]["function"]["name"] == "get_weather"


BARE_STRINGS: Sequence[Callable[[Surface], object]] = [
    lambda m: m.openai.chat().reply_stream("abc"),
    lambda m: m.anthropic.messages().reply_stream("abc"),
    lambda m: m.gemini.generate_content().reply_stream("abc"),
    lambda m: m.ollama.chat().reply_stream("abc"),
    lambda m: m.ollama.generate().reply_stream("abc"),
    lambda m: m.a2a().reply_events("abc"),
    lambda m: m.a2a().reply_events_then_error("abc", 1, "x"),
    lambda m: m.a2a().reply_bare_events("abc"),
    lambda m: m.openai.moderations().reply(category=ModerationCategory("violence", 0.9, input_types="text")),
    lambda m: m.openai.embeddings().reply_embeddings("ab"),  # pyright: ignore[reportArgumentType]
    lambda m: m.gemini.embed_content().reply_embeddings([0.1], "ab"),  # pyright: ignore[reportArgumentType]
]


@pytest.mark.parametrize("call", BARE_STRINGS)
def test_a_bare_string_is_not_a_list(call: Callable[[Surface], object]) -> None:
    # [CLIENT-109, CLIENT-102]
    admin = FakeAdmin()
    with pytest.raises(TypeError, match="not a string"):
        call(Surface(admin))
    assert admin.registered == []


BOOLS: Sequence[Callable[[Surface], object]] = [
    lambda m: Match.near(True),
    lambda m: Match.near(1, True),
    lambda m: m.openai.chat().temperature(True),
    lambda m: m.openai.chat().max_output_tokens(True),
    lambda m: m.openai.chat().seed(True),
    lambda m: m.anthropic.messages().top_k(True),
    lambda m: m.ollama.chat().top_k(True),
    lambda m: m.ollama.chat().seed(True),
    lambda m: m.gemini.generate_content().top_k(True),
    lambda m: m.gemini.generate_content().seed(True),
    lambda m: m.gemini.embed_content().output_dimensionality(True),
    lambda m: m.mcp().reply_rpc_error(True, "x"),
    lambda m: m.a2a().reply_rpc_error(True, "x"),
    lambda m: m.a2a().reply_events_then_error([], True, "x"),
    lambda m: m.openai.embeddings().reply_embeddings([True]),
    lambda m: m.gemini.embed_content().reply_embeddings([0.1], [False]),
    lambda m: m.ollama.embed().reply_embeddings(True),  # pyright: ignore[reportArgumentType]
    lambda m: m.openai.moderations().reply(category=ModerationCategory("violence", True)),
    lambda m: StreamScript().close(True),
    lambda m: m.ollama.embed().reply_embeddings(["1"]),  # pyright: ignore[reportArgumentType]
]


@pytest.mark.parametrize("call", BOOLS)
def test_a_bool_is_not_a_number(call: Callable[[Surface], object]) -> None:
    # [CLIENT-109, CLIENT-97]
    admin = FakeAdmin()
    with pytest.raises(TypeError):
        call(Surface(admin))
    assert admin.registered == []


@pytest.mark.parametrize("count", [True, 1.0])
def test_event_counts_are_integers(mokksy: MokksyScope, count: Any) -> None:
    # [CLIENT-109]
    query = EventQuery.request("/never")
    with pytest.raises(TypeError):
        mokksy.await_events(query, count, timeout=0)
    with pytest.raises(TypeError):
        mokksy.verify_events(query, count)


def test_reply_error_sends_json_null(mokksy: MokksyScope) -> None:
    # [CLIENT-104]
    mokksy.get("/null").reply_error(500, json=None)
    r = httpx.get(f"{mokksy.base_url}/null")
    assert (r.status_code, r.headers["content-type"], r.text) == (500, "application/json", "null")


def test_empty_headers_alone_are_an_empty_reply(mokksy_server: Mokksy) -> None:
    # [CLIENT-108, CLIENT-109]
    scope = mokksy_server.scope()
    with pytest.raises(ValueError, match="empty reply"):
        scope.get("/empty").reply(headers={})
    assert scope.stubs() == []


def test_vertex_and_reply_header_keep_the_subclass() -> None:
    # [CLIENT-115]
    class Vertex(Gemini):
        pass

    class Socket(WebSocketStub):
        pass

    admin = FakeAdmin()
    assert type(Vertex(admin).vertex("p", "l")) is Vertex
    headed = Socket(admin, "/ws").reply_header("a", "b")
    assert type(headed) is Socket
    with pytest.raises(TypeError, match="handshake"):
        headed.on_message()


def test_json_bodies_built_by_the_client_are_compact() -> None:
    # [CLIENT-66]
    admin = FakeAdmin()
    surface = Surface(admin)
    surface.gemini.count_tokens().reply(3, cached=1)
    surface.agent_card({"name": "a", "version": "1"})
    assert [s["reply"]["body"] for s in payloads(admin)] == [
        '{"totalTokens":3,"cachedContentTokenCount":1}',
        '{"name":"a","version":"1"}',
    ]


def test_an_ollama_error_beats_a_streaming_reply(mokksy: MokksyScope) -> None:
    # [CLIENT-36, CLIENT-105]
    mokksy.ollama.chat().reply_stream(["a"])
    mokksy.ollama.chat().reply_error(500, message="m")
    assert status(mokksy, "/api/chat", {"model": "x", "messages": []}) == 500


def test_a_gemini_error_carries_no_stream_offset() -> None:
    # [CLIENT-105]
    admin = FakeAdmin()
    Surface(admin).gemini.generate_content().reply_error(500, message="m")
    assert "match" not in payloads(admin)[0]


def test_a_refused_handshake_carries_the_reply_header() -> None:
    # [CLIENT-84]
    admin = FakeAdmin()
    WebSocketStub(admin, "/ws").reply_header("a", "b").reply_error(503, message="m", retry_after=1)
    assert payloads(admin)[0]["reply"] == {
        "kind": "raw",
        "status": 503,
        "body": "m",
        "headers": {"a": "b", "retry-after": "1"},
        "contentType": "text/plain",
    }
