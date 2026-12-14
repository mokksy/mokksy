import json
import time
import uuid
from collections.abc import Mapping
from types import MappingProxyType
from typing import Any

import httpx
import pytest

from mokksy import JsonValue, MokksyClient, MokksyError


def post(mokksy: MokksyClient, path: str, body: dict[str, Any]) -> httpx.Response:
    return httpx.post(f"{mokksy.base_url}{path}", json=body, timeout=10)


def unique(prefix: str) -> str:
    return f"{prefix}-{uuid.uuid4()}"


def chat_body(model: str, **extra: Any) -> dict[str, Any]:
    return {"model": model, "messages": [{"role": "user", "content": "hi"}], **extra}


def sse_data(response: httpx.Response) -> str:
    return "\n".join(line for line in response.text.splitlines() if line.startswith("data:"))


# --- groups and builders ---


def test_groups_and_builders_are_reachable(mokksy: MokksyClient) -> None:
    # [PY-40, CLIENT-27, CLIENT-28]
    _ = [
        mokksy.openai.chat(),
        mokksy.openai.responses(),
        mokksy.openai.embeddings(),
        mokksy.openai.moderation(),
        mokksy.anthropic.messages(),
        mokksy.gemini.generate("m"),
        mokksy.ollama.chat(),
        mokksy.ollama.generate(),
        mokksy.ollama.embed(),
        mokksy.mcp(),
        mokksy.a2a(),
    ]  # constructing every builder must not raise
    assert not hasattr(mokksy.ollama.generate(), "user_message_contains")
    assert not hasattr(mokksy.gemini.generate("m"), "model")
    assert not hasattr(mokksy.ollama.embed(), "reply_text")
    assert not hasattr(mokksy.ollama.generate(), "reply_tool_calls")


# --- OpenAI chat ---


def test_openai_buffered_and_stream_stubs_for_same_model_do_not_collide(mokksy: MokksyClient) -> None:
    # [CLIENT-36, PY-40]
    model = unique("gpt")
    buffered = mokksy.openai.chat().model(model).reply_text("buffered")
    streamed = mokksy.openai.chat().model(model).reply_stream(["str", "eamed"])

    missing = post(mokksy, "/v1/chat/completions", chat_body(model))
    off = post(mokksy, "/v1/chat/completions", chat_body(model, stream=False))
    on = post(mokksy, "/v1/chat/completions", chat_body(model, stream=True))

    assert [r.json()["choices"][0]["message"]["content"] for r in (missing, off)] == ["buffered", "buffered"]
    assert on.headers["content-type"].startswith("text/event-stream")
    assert "str" in sse_data(on) and "eamed" in sse_data(on)
    buffered.verify(times=2)
    streamed.verify(times=1)


def test_openai_chat_matchers(mokksy: MokksyClient) -> None:
    # [CLIENT-36, PY-40]
    model = unique("gpt")
    stub = (
        mokksy.openai.chat()
        .model(model)
        .temperature(0.7)
        .top_p(0.9)
        .seed(42)
        .max_tokens(100)
        .user_message_contains("weather")
        .system_message_contains("pirate")
        .reply_text("ahoy")
    )
    body = {
        "model": model,
        "temperature": 0.699999988,
        "top_p": 0.9,
        "seed": 42,
        "max_completion_tokens": 100,
        "messages": [
            {"role": "system", "content": "You are a pirate"},
            {"role": "user", "content": "What is the weather?"},
        ],
    }
    assert post(mokksy, "/v1/chat/completions", body).json()["choices"][0]["message"]["content"] == "ahoy"
    stub.verify(times=1)
    for wrong in ({"seed": 43}, {"max_completion_tokens": 99}, {"temperature": 0.5}):
        assert post(mokksy, "/v1/chat/completions", {**body, **wrong}).status_code == 404
    stub.verify(times=1)
    assert len(mokksy.unmatched_requests(stub.id)) == 3


def test_openai_chat_header_body_contains_once_and_delay(mokksy: MokksyClient) -> None:
    # [CLIENT-21]
    model = unique("gpt")
    stub = (
        mokksy.openai.chat()
        .model(model)
        .header("x-test", "yes")
        .body_contains("hi")
        .once()
        .delay(0.05)
        .reply_text("once")
    )
    url = f"{mokksy.base_url}/v1/chat/completions"
    body = chat_body(model)

    assert httpx.post(url, json=body, headers={"x-test": "no"}).status_code == 404
    started = time.monotonic()
    ok = httpx.post(url, json=body, headers={"x-test": "yes"})
    assert ok.json()["choices"][0]["message"]["content"] == "once"
    assert time.monotonic() - started >= 0.05
    assert httpx.post(url, json=body, headers={"x-test": "yes"}).status_code == 404
    stub.verify(times=1)


def test_openai_chat_finish_reason(mokksy: MokksyClient) -> None:
    # [PY-40]
    model = unique("gpt")
    mokksy.openai.chat().model(model).finish_reason("length").reply_text("cut")
    assert post(mokksy, "/v1/chat/completions", chat_body(model)).json()["choices"][0]["finish_reason"] == "length"


def test_openai_tool_calls(mokksy: MokksyClient) -> None:
    # [PY-40, CLIENT-24]
    model = unique("gpt")
    mokksy.openai.chat().model(model).tool_call("get_weather", {"city": "Paris"}).reply_tool_calls()
    choice = post(mokksy, "/v1/chat/completions", chat_body(model)).json()["choices"][0]
    call = choice["message"]["tool_calls"][0]["function"]
    assert (call["name"], json.loads(call["arguments"])) == ("get_weather", {"city": "Paris"})
    assert choice["finish_reason"] == "tool_calls"


def test_reply_tool_calls_without_tool_calls_fails(mokksy: MokksyClient) -> None:
    # [CLIENT-24]
    for builder in (mokksy.openai.chat(), mokksy.anthropic.messages(), mokksy.ollama.chat()):
        with pytest.raises(MokksyError, match="tool_call"):
            builder.reply_tool_calls()


@pytest.mark.parametrize("stream", [True, False, None])
def test_error_beats_replies_with_the_same_filters(mokksy: MokksyClient, stream: bool | None) -> None:
    # [CLIENT-36, CLIENT-23]
    model = unique("gpt")
    mokksy.openai.chat().model(model).reply_text("text")
    mokksy.openai.chat().model(model).reply_stream(["chunk"])
    error = mokksy.openai.chat().model(model).reply_error(429, '{"error":"slow down"}')
    extra = {} if stream is None else {"stream": stream}
    r = post(mokksy, "/v1/chat/completions", chat_body(model, **extra))
    assert (r.status_code, r.json()) == (429, {"error": "slow down"})
    error.verify(times=1)


def test_openai_stream_with_tool_calls(mokksy: MokksyClient) -> None:
    # [CLIENT-24, CLIENT-36]
    model = unique("gpt")
    mokksy.openai.chat().model(model).tool_call("lookup", {"q": "x"}).reply_stream([])
    r = post(mokksy, "/v1/chat/completions", chat_body(model, stream=True))
    assert "lookup" in sse_data(r)


# --- OpenAI other endpoints ---


def test_openai_responses_temperature_and_stream(mokksy: MokksyClient) -> None:
    # [CLIENT-36]
    model = unique("gpt")
    buffered = mokksy.openai.responses().model(model).temperature(0.7).max_output_tokens(50).reply_text("resp")
    streamed = mokksy.openai.responses().model(model).temperature(0.7).max_output_tokens(50).reply_stream(["a", "b"])
    body = {"model": model, "input": "hello", "temperature": 0.699999988, "max_output_tokens": 50}

    r = post(mokksy, "/v1/responses", body)
    assert r.json()["output"][0]["content"][0]["text"] == "resp"
    s = post(mokksy, "/v1/responses", {**body, "stream": True})
    assert "response.output_text.delta" in s.text
    assert post(mokksy, "/v1/responses", {**body, "max_output_tokens": 51}).status_code == 404
    buffered.verify(times=1)
    streamed.verify(times=1)


def test_openai_responses_input_matching(mokksy: MokksyClient) -> None:
    # [CLIENT-36]
    model = unique("gpt")
    stub = (
        mokksy.openai.responses()
        .model(model)
        .instructions_contains("terse")
        .user_message_contains("ping")
        .reply_text("pong")
    )
    body = {"model": model, "instructions": "be terse", "input": "ping"}

    assert post(mokksy, "/v1/responses", body).json()["output"][0]["content"][0]["text"] == "pong"
    assert post(mokksy, "/v1/responses", {**body, "instructions": "be verbose"}).status_code == 404
    assert post(mokksy, "/v1/responses", {**body, "input": "other"}).status_code == 404
    stub.verify(times=1)


def test_openai_responses_error_priority(mokksy: MokksyClient) -> None:
    # [CLIENT-23]
    model = unique("gpt")
    mokksy.openai.responses().model(model).instructions_contains("terse").user_message_contains("ping").reply_text(
        "pong"
    )
    mokksy.openai.responses().model(model).instructions_contains("terse").user_message_contains("ping").reply_error(
        503, "{}"
    )
    body = {"model": model, "instructions": "be terse", "input": "ping"}
    assert post(mokksy, "/v1/responses", body).status_code == 503


def test_openai_embeddings(mokksy: MokksyClient) -> None:
    # [PY-40]
    model = unique("emb")
    stub = mokksy.openai.embeddings().model(model).input_contains("alpha").reply_embeddings([0.5, 0.25], [1.0, 0.0])
    r = post(mokksy, "/v1/embeddings", {"model": model, "input": ["alpha", "beta"]})
    assert [d["embedding"] for d in r.json()["data"]] == [[0.5, 0.25], [1.0, 0.0]]
    stub.verify(times=1)


def test_openai_moderation(mokksy: MokksyClient) -> None:
    # [PY-40]
    model = unique("mod")
    mokksy.openai.moderation().model(model).input_contains("bad").category("violence", 0.9).reply_flagged(True)
    result = post(mokksy, "/v1/moderations", {"model": model, "input": "something bad"}).json()["results"][0]
    assert result["flagged"] is True
    assert result["categories"]["violence"] is True
    assert result["category_scores"]["violence"] == 0.9


# --- Anthropic ---


def anthropic_body(model: str, **extra: Any) -> dict[str, Any]:
    return {"model": model, "max_tokens": 64, "messages": [{"role": "user", "content": "hi"}], **extra}


def test_anthropic_buffered_and_stream_stubs_for_same_model_do_not_collide(mokksy: MokksyClient) -> None:
    # [CLIENT-36]
    model = unique("claude")
    buffered = mokksy.anthropic.messages().model(model).reply_text("buffered")
    streamed = mokksy.anthropic.messages().model(model).reply_stream(["str", "eamed"])

    assert post(mokksy, "/v1/messages", anthropic_body(model)).json()["content"][0]["text"] == "buffered"
    assert post(mokksy, "/v1/messages", anthropic_body(model, stream=False)).json()["content"][0]["text"] == "buffered"
    on = post(mokksy, "/v1/messages", anthropic_body(model, stream=True))
    assert on.headers["content-type"].startswith("text/event-stream")
    assert "content_block_delta" in on.text
    buffered.verify(times=2)
    streamed.verify(times=1)


def test_anthropic_matchers(mokksy: MokksyClient) -> None:
    # [CLIENT-36, PY-40]
    model = unique("claude")
    stub = (
        mokksy.anthropic.messages()
        .model(model)
        .temperature(0.3)
        .top_p(0.8)
        .top_k(40)
        .max_tokens(64)
        .system_message_contains("pirate")
        .user_message_contains("hi")
        .finish_reason("max_tokens")
        .reply_text("ok")
    )
    body = anthropic_body(model, temperature=0.300000012, top_p=0.8, top_k=40, system="You are a pirate")
    r = post(mokksy, "/v1/messages", body)
    assert (r.json()["content"][0]["text"], r.json()["stop_reason"]) == ("ok", "max_tokens")
    assert post(mokksy, "/v1/messages", {**body, "top_k": 41}).status_code == 404
    assert post(mokksy, "/v1/messages", {**body, "max_tokens": 65}).status_code == 404
    stub.verify(times=1)


def test_anthropic_tool_calls_and_error_priority(mokksy: MokksyClient) -> None:
    # [CLIENT-24, CLIENT-36, CLIENT-23]
    model = unique("claude")
    mokksy.anthropic.messages().model(model).tool_call("calc", {"x": 1}).reply_tool_calls()
    block = post(mokksy, "/v1/messages", anthropic_body(model)).json()["content"][0]
    assert (block["type"], block["name"], block["input"]) == ("tool_use", "calc", {"x": 1})

    other = unique("claude")
    mokksy.anthropic.messages().model(other).reply_text("fine")
    mokksy.anthropic.messages().model(other).reply_error(529, '{"type":"error"}')
    assert post(mokksy, "/v1/messages", anthropic_body(other)).status_code == 529


# --- Gemini ---


def gemini_body(**extra: Any) -> dict[str, Any]:
    return {"contents": [{"role": "user", "parts": [{"text": "hi"}]}], **extra}


def test_gemini_generate_text_and_matchers(mokksy: MokksyClient) -> None:
    # [PY-40, CLIENT-27, CLIENT-36, CLIENT-29]
    model = unique("gemini")
    stub = (
        mokksy.gemini.generate(model)
        .temperature(0.5)
        .top_p(0.9)
        .top_k(40)
        .seed(7)
        .max_output_tokens(32)
        .system_message_contains("pirate")
        .user_message_contains("hi")
        .finish_reason("MAX_TOKENS")
        .reply_text("ahoy")
    )
    config = {"temperature": 0.5, "topP": 0.9, "topK": 40.0000001, "seed": 7, "maxOutputTokens": 32}
    body = gemini_body(generationConfig=config, systemInstruction={"parts": [{"text": "a pirate"}]})
    candidate = post(mokksy, f"/v1beta/models/{model}:generateContent", body).json()["candidates"][0]
    assert candidate["content"]["parts"][0]["text"] == "ahoy"
    assert candidate["finishReason"] == "MAX_TOKENS"
    wrong = gemini_body(generationConfig={**config, "seed": 8}, systemInstruction={"parts": [{"text": "a pirate"}]})
    assert post(mokksy, f"/v1beta/models/{model}:generateContent", wrong).status_code == 404
    stub.verify(times=1)


def test_gemini_api_version_override(mokksy: MokksyClient) -> None:
    # [PY-40, CLIENT-27, CLIENT-29]
    model = unique("gemini")
    stub = mokksy.gemini.generate(model, api_version="v1").reply_text("v1")
    assert post(mokksy, f"/v1/models/{model}:generateContent", gemini_body()).status_code == 200
    assert post(mokksy, f"/v1beta/models/{model}:generateContent", gemini_body()).status_code == 404
    stub.verify(times=1)


def test_gemini_function_calls_and_stream(mokksy: MokksyClient) -> None:
    # [PY-40, CLIENT-27, CLIENT-28, CLIENT-29]
    model = unique("gemini")
    mokksy.gemini.generate(model).reply_function_calls({"name": "f", "args": {"a": 1}}, {"name": "g"})
    streamed = mokksy.gemini.generate(model).reply_stream(["he", "llo"], function_calls=[{"name": "h"}])

    parts = post(mokksy, f"/v1beta/models/{model}:generateContent", gemini_body()).json()["candidates"][0]["content"][
        "parts"
    ]
    assert [p["functionCall"]["name"] for p in parts] == ["f", "g"]
    assert parts[0]["functionCall"]["args"] == {"a": 1}

    r = post(mokksy, f"/v1beta/models/{model}:streamGenerateContent?alt=sse", gemini_body())
    assert r.status_code == 200
    frames = [json.loads(line.removeprefix("data:")) for line in sse_data(r).splitlines()]
    texts = [p["text"] for f in frames for p in f["candidates"][0]["content"]["parts"] if "text" in p]
    calls = [
        p["functionCall"]["name"] for f in frames for p in f["candidates"][0]["content"]["parts"] if "functionCall" in p
    ]
    assert "".join(texts) == "hello"
    assert calls == ["h"]
    streamed.verify(times=1)


def test_gemini_reply_error_answers_generate_content(mokksy: MokksyClient) -> None:
    # [CLIENT-23, CLIENT-36, PY-40, CLIENT-29]
    model = unique("gemini")
    mokksy.gemini.generate(model).reply_text("fine")
    mokksy.gemini.generate(model).reply_error(500, '{"error":{"code":500}}')
    r = post(mokksy, f"/v1beta/models/{model}:generateContent", gemini_body())
    assert (r.status_code, r.json()) == (500, {"error": {"code": 500}})


# --- Ollama ---


def test_ollama_chat_text_answers_stream_false_and_stream_answers_absent_or_true(mokksy: MokksyClient) -> None:
    # [CLIENT-36]
    model = unique("llama")
    buffered = mokksy.ollama.chat().model(model).reply_text("buffered")
    streamed = mokksy.ollama.chat().model(model).reply_stream(["a", "b"])

    off = post(mokksy, "/api/chat", chat_body(model, stream=False))
    assert off.json()["message"]["content"] == "buffered"
    for extra in ({}, {"stream": True}):
        lines = [json.loads(line) for line in post(mokksy, "/api/chat", chat_body(model, **extra)).text.splitlines()]
        assert [line["done"] for line in lines] == [False] * (len(lines) - 1) + [True]
        assert len(lines) >= 3
    buffered.verify(times=1)
    streamed.verify(times=2)


def test_ollama_chat_matchers_and_error_priority(mokksy: MokksyClient) -> None:
    # [CLIENT-36, CLIENT-23]
    model = unique("llama")
    stub = (
        mokksy.ollama.chat()
        .model(model)
        .temperature(0.7)
        .top_p(0.9)
        .top_k(40)
        .seed(1)
        .max_tokens(20)
        .user_message_contains("hello")
        .system_message_contains("terse")
        .reply_text("hey")
    )
    options = {"temperature": 0.699999988, "top_p": 0.9, "top_k": 40, "seed": 1, "num_predict": 20}
    body = {
        "model": model,
        "stream": False,
        "options": options,
        "messages": [{"role": "system", "content": "be terse"}, {"role": "user", "content": "hello"}],
    }
    assert post(mokksy, "/api/chat", body).json()["message"]["content"] == "hey"
    assert post(mokksy, "/api/chat", {**body, "options": {**options, "top_k": 41}}).status_code == 404
    stub.verify(times=1)

    other = unique("llama")
    mokksy.ollama.chat().model(other).reply_text("t")
    mokksy.ollama.chat().model(other).reply_error(500, "{}")
    for extra in ({}, {"stream": False}, {"stream": True}):
        assert post(mokksy, "/api/chat", chat_body(other, **extra)).status_code == 500


def test_ollama_chat_tool_call(mokksy: MokksyClient) -> None:
    # [CLIENT-24, PY-40]
    model = unique("llama")
    mokksy.ollama.chat().model(model).tool_call("lookup", {"q": "x"}).reply_tool_calls()
    message = post(mokksy, "/api/chat", chat_body(model, stream=False)).json()["message"]
    assert message["content"] == ""
    assert message["tool_calls"][0]["function"] == {"name": "lookup", "arguments": {"q": "x"}}


def test_ollama_generate(mokksy: MokksyClient) -> None:
    # [CLIENT-36, PY-40]
    model = unique("llama")
    buffered = mokksy.ollama.generate().model(model).prompt_contains("sky").system_contains("poet").reply_text("blue")
    streamed = (
        mokksy.ollama.generate().model(model).prompt_contains("sky").system_contains("poet").reply_stream(["bl", "ue"])
    )
    body = {"model": model, "prompt": "the sky", "system": "poet"}

    assert post(mokksy, "/api/generate", {**body, "stream": False}).json()["response"] == "blue"
    lines = [json.loads(line) for line in post(mokksy, "/api/generate", body).text.splitlines()]
    assert lines[-1]["done"] is True
    assert len(lines) >= 3
    for wrong in ({"system": "chef"}, {"prompt": "the sea"}):
        assert post(mokksy, "/api/generate", {**body, **wrong, "stream": False}).status_code == 404
    buffered.verify(times=1)
    streamed.verify(times=1)


def test_ollama_embed(mokksy: MokksyClient) -> None:
    # [PY-40]
    model = unique("embed")
    stub = mokksy.ollama.embed().model(model).input_contains("x").reply_embeddings([1.0, 2.0])
    assert post(mokksy, "/api/embed", {"model": model, "input": "x"}).json()["embeddings"] == [[1.0, 2.0]]
    stub.verify(times=1)


# --- MCP ---


def rpc(method: str, id: str | int, **params: Any) -> dict[str, Any]:
    return {"jsonrpc": "2.0", "id": id, "method": method, "params": params}


def test_mcp_echoes_string_id_and_matches_tool(mokksy: MokksyClient) -> None:
    # [SRV-88, PY-40, CLIENT-20]
    path = f"/mcp-{uuid.uuid4()}"
    stub = mokksy.mcp(path).method("tools/call").tool_name("echo").reply_tool_text("pong")
    r = post(mokksy, path, rpc("tools/call", "req-1", name="echo", arguments={}))
    assert r.json() == {
        "jsonrpc": "2.0",
        "id": "req-1",
        "result": {"content": [{"type": "text", "text": "pong"}], "isError": False},
    }
    assert post(mokksy, path, rpc("tools/call", 2, name="other")).status_code == 404
    stub.verify(times=1)


def test_mcp_result_sse_error_prompt_and_resource(mokksy: MokksyClient) -> None:
    # [PY-40, PY-41, CLIENT-20]
    path = f"/mcp-{uuid.uuid4()}"
    mokksy.mcp(path).method("prompts/get").prompt_name("p").reply_result({"messages": []})
    mokksy.mcp(path).method("resources/read").resource_uri("file:///x").reply_result_as_sse({"contents": []})
    mokksy.mcp(path).method("resources/read").resource_uri("file:///missing").reply_rpc_error(-32002, "nope")

    assert post(mokksy, path, rpc("prompts/get", 1, name="p")).json()["result"] == {"messages": []}
    sse = post(mokksy, path, rpc("resources/read", 2, uri="file:///x"))
    assert sse.headers["content-type"].startswith("text/event-stream")
    assert '"contents"' in sse.text
    error = post(mokksy, path, rpc("resources/read", 3, uri="file:///missing")).json()["error"]
    assert (error["code"], error["message"]) == (-32002, "nope")


# --- A2A and agent card ---


def test_a2a_result_echoes_id_unless_pinned(mokksy: MokksyClient) -> None:
    # [PY-40, CLIENT-20]
    echo, pinned = f"/a2a-{uuid.uuid4()}", f"/a2a-{uuid.uuid4()}"
    mokksy.a2a(echo).method("SendMessage").reply_result({"ok": True})
    mokksy.a2a(pinned).method("SendMessage").response_id("fixed").reply_result({"ok": True})
    assert post(mokksy, echo, rpc("SendMessage", "abc")).json()["id"] == "abc"
    assert post(mokksy, pinned, rpc("SendMessage", "abc")).json()["id"] == "fixed"


def test_a2a_error_and_events(mokksy: MokksyClient) -> None:
    # [PY-40, CLIENT-20]
    path = f"/a2a-{uuid.uuid4()}"
    mokksy.a2a(path).method("Err").reply_rpc_error(-32001, "gone")
    mokksy.a2a(path).method("Stream").reply_events([{"n": 1}, {"n": 2}])
    mokksy.a2a(path).method("Broken").reply_events_then_error([{"n": 1}], -32000, "boom")
    mokksy.a2a(path).method("Bare").reply_bare_events([{"n": 9}])

    assert post(mokksy, path, rpc("Err", 1)).json()["error"] == {"code": -32001, "message": "gone"}
    stream = sse_data(post(mokksy, path, rpc("Stream", 2)))
    assert '"n":1' in stream and '"n":2' in stream and '"result"' in stream
    broken = sse_data(post(mokksy, path, rpc("Broken", 3)))
    assert '"error"' in broken and "boom" in broken
    bare = sse_data(post(mokksy, path, rpc("Bare", 4)))
    assert '"n":9' in bare and '"jsonrpc"' not in bare


@pytest.mark.parametrize("prefix", ["", "/agents/one"])
def test_agent_card(mokksy: MokksyClient, prefix: str) -> None:
    # [CLIENT-25, PY-40, CLIENT-20]
    prefix = f"{prefix}/{uuid.uuid4()}" if prefix else prefix
    card: dict[str, JsonValue] = {"name": "Agent", "skills": [{"id": "s", "tags": None}]}
    stub = mokksy.agent_card(card, prefix=prefix)
    r = httpx.get(f"{mokksy.base_url}{prefix}/.well-known/agent-card.json")
    assert r.status_code == 200 and r.json() == card
    stub.verify(times=1)


def test_agent_card_delay_is_applied(mokksy: MokksyClient) -> None:
    # [PY-43]
    prefix = f"/{uuid.uuid4()}"
    stub = mokksy.agent_card({"name": "Agent"}, prefix=prefix, delay=0.05)
    started = time.monotonic()
    assert httpx.get(f"{mokksy.base_url}{prefix}/.well-known/agent-card.json").status_code == 200
    assert time.monotonic() - started >= 0.05
    stub.verify(times=1)


def test_agent_card_negative_delay_raises_value_error(mokksy: MokksyClient) -> None:
    # [PY-43]
    with pytest.raises(ValueError):
        mokksy.agent_card({"name": "Agent"}, delay=-1)


def test_agent_card_and_register_accept_read_only_mappings(mokksy: MokksyClient) -> None:
    # [PY-41]
    prefix = f"/{uuid.uuid4()}"
    mokksy.agent_card(MappingProxyType({"name": "Agent"}), prefix=prefix)
    assert httpx.get(f"{mokksy.base_url}{prefix}/.well-known/agent-card.json").json() == {"name": "Agent"}

    path = f"/ro-{uuid.uuid4()}"
    read_only: Mapping[str, JsonValue] = MappingProxyType(
        {"method": "GET", "path": path, "respond": {"kind": "raw", "body": "ro"}}
    )
    stub = mokksy.register(read_only)
    assert httpx.get(f"{mokksy.base_url}{path}").text == "ro"
    stub.verify(times=1)


def test_match_equals_rejects_json_null(mokksy: MokksyClient) -> None:
    # [PY-41]
    with pytest.raises(ValueError, match="null"):
        mokksy.stub("POST", "/x").match_equals("/v", None)


# --- structured values ---


@pytest.mark.parametrize("value", [{"a": [1, 2]}, [1, "x", None], "plain", 1.5, True, 0])
def test_match_equals_accepts_native_json_values(mokksy: MokksyClient, value: JsonValue) -> None:
    # [PY-41]
    path = f"/eq-{uuid.uuid4()}"
    stub = mokksy.stub("POST", path).match_equals("/v", value).reply_text("hit")
    assert post(mokksy, path, {"v": value}).text == "hit"
    assert post(mokksy, path, {"v": "other-value"}).status_code == 404
    stub.verify(times=1)


@pytest.mark.parametrize("value", [float("nan"), float("inf"), float("-inf")])
def test_non_finite_floats_raise_value_error_before_any_admin_request(mokksy: MokksyClient, value: float) -> None:
    # [PY-43]
    with pytest.raises(ValueError):
        mokksy.stream_command("any-id", "chunk", value)
    with pytest.raises(ValueError):
        mokksy.agent_card({"name": "Agent", "score": value})
    with pytest.raises(ValueError):
        mokksy.register({"method": "GET", "path": "/nan", "respond": {"kind": "raw", "body": "x", "n": value}})
    with pytest.raises(ValueError):
        mokksy.stub("GET", "/nan").reply_json({"n": value})


def test_register_sends_a_string_stub_verbatim(mokksy: MokksyClient) -> None:
    # [PY-43]
    with pytest.raises(MokksyError, match="Stub rejected: 400"):
        mokksy.register('{"method": "GET", "path": "/nan", "n": NaN}')
