# [SRV-80, SRV-145]
# snips-start: blog_stream
from collections.abc import Callable

import openai
import pytest
from mokksy import MokksyScope, SseScript
from openai import OpenAI


@pytest.fixture
def client(mokksy: MokksyScope) -> OpenAI:
    return OpenAI(base_url=f"{mokksy.base_url}/v1", api_key="test-key", max_retries=0, timeout=5)


def render_reply(client: OpenAI, model: str, render: Callable[[str], None]) -> str:
    text = ""
    finish_reason = None
    with client.chat.completions.create(
        model=model, messages=[{"role": "user", "content": "When does the train leave?"}], stream=True
    ) as stream:
        for chunk in stream:
            for choice in chunk.choices:
                if choice.delta.content:
                    text += choice.delta.content
                    render(text)
                finish_reason = choice.finish_reason or finish_reason
    if finish_reason != "stop":
        raise RuntimeError("Reply did not finish normally")
    return text
# snips-end: blog_stream


# snips-start: blog_stream_deltas
def test_renders_partial_text(mokksy: MokksyScope, client: OpenAI) -> None:
    model = "train-stream"
    mokksy.openai.chat().model(model).reply_stream(["The train leaves", " at 18:10."])
    updates: list[str] = []

    completed = render_reply(client, model, updates.append)

    assert updates == ["The train leaves", "The train leaves at 18:10."]
    assert completed == "The train leaves at 18:10."
# snips-end: blog_stream_deltas


# snips-start: blog_stream_rate_limit
def test_renders_nothing_when_the_request_is_rejected(mokksy: MokksyScope, client: OpenAI) -> None:
    model = "train-rate-limit"
    mokksy.openai.chat().model(model).reply_error(429, message="Too many requests", type="rate_limit_error")
    updates: list[str] = []

    with pytest.raises(openai.RateLimitError):
        render_reply(client, model, updates.append)
    assert updates == []
# snips-end: blog_stream_rate_limit


# snips-start: blog_stream_dropped
def test_keeps_the_partial_text_when_the_connection_drops(mokksy: MokksyScope, client: OpenAI) -> None:
    model = "train-dropped"
    mokksy.sse("/v1/chat/completions").body("/model", model).reply_script(
        SseScript()
        .send({
            "id": "chunk-1", "object": "chat.completion.chunk", "created": 0, "model": model,
            "choices": [{"index": 0, "delta": {"content": "The train leaves"}, "finish_reason": None}],
        })
        .abort(delay=0.05)
    )
    updates: list[str] = []

    with pytest.raises(openai.APIConnectionError):
        render_reply(client, model, updates.append)
    assert updates == ["The train leaves"]
# snips-end: blog_stream_dropped
