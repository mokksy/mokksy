from typing import Any

from raw_http import post, unique

from mokksy import MokksyClient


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
        .max_output_tokens(64)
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


def test_anthropic_error_beats_a_reply_with_the_same_filters(mokksy: MokksyClient) -> None:
    # [CLIENT-36, CLIENT-23]
    model = unique("claude")
    mokksy.anthropic.messages().model(model).reply_text("fine")
    mokksy.anthropic.messages().model(model).reply_error(529, '{"type":"error"}')
    assert post(mokksy, "/v1/messages", anthropic_body(model)).status_code == 529


def test_anthropic_matches_tool_results(mokksy: MokksyClient) -> None:
    # [CLIENT-67]
    model = unique("claude")
    stub = mokksy.anthropic.messages().model(model).tool_result_contains("sunny").reply_text("ok")

    block = {"type": "tool_result", "tool_use_id": "t1", "content": [{"type": "text", "text": "sunny"}]}
    result = anthropic_body(model, messages=[{"role": "user", "content": [block]}])
    plain = anthropic_body(model, messages=[{"role": "user", "content": "sunny"}])

    assert post(mokksy, "/v1/messages", plain).status_code == 404
    assert post(mokksy, "/v1/messages", result).status_code == 200
    stub.verify(times=1)
