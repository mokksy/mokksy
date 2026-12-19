import time

import httpx
import pytest
from raw_http import chat_body, post, sse_data, unique

from mokksy import MokksyClient, MokksyError

# --- chat ---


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


def test_reply_tool_calls_without_tool_calls_fails(mokksy: MokksyClient) -> None:
    # [CLIENT-24]
    for builder in (mokksy.openai.chat(), mokksy.anthropic.messages(), mokksy.ollama.chat()):
        with pytest.raises(MokksyError, match="tool_call"):
            builder.reply_tool_calls()


def test_builders_offer_only_their_endpoint_methods(mokksy: MokksyClient) -> None:
    # [CLIENT-28]
    assert not hasattr(mokksy.ollama.generate(), "user_message_contains")
    assert not hasattr(mokksy.ollama.generate(), "reply_tool_calls")
    assert not hasattr(mokksy.ollama.embed(), "reply_text")
    assert not hasattr(mokksy.gemini.generate("m"), "model")  # the model is in the URL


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


# --- responses ---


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


def test_openai_matches_tool_results(mokksy: MokksyClient) -> None:
    # [CLIENT-67]
    model = unique("gpt")
    chat = mokksy.openai.chat().model(model).tool_result_contains("sunny").reply_text("chat")
    responses = mokksy.openai.responses().model(model).tool_result_contains("sunny").reply_text("responses")

    result = {"role": "tool", "tool_call_id": "c1", "content": "sunny"}
    output = {"type": "function_call_output", "call_id": "c1", "output": "sunny"}

    assert post(mokksy, "/v1/chat/completions", chat_body(model)).status_code == 404
    assert post(mokksy, "/v1/chat/completions", {"model": model, "messages": [result]}).status_code == 200
    assert post(mokksy, "/v1/responses", {"model": model, "input": [output]}).status_code == 200
    chat.verify(times=1)
    responses.verify(times=1)
