import json
from collections.abc import Iterator
from contextlib import closing
from typing import Any

import httpx
import ollama
import pytest
from _helpers import SDK_TIMEOUT, SHORT_TIMEOUT, SLOW_REPLY, new_model
from ollama import ChatResponse, Client, Message

from mokksy import MokksyClient

USER_HI = [Message(role="user", content="hi")]
WEATHER = {"city": "Tallinn"}


def ollama_at(mokksy: MokksyClient, timeout: float = SDK_TIMEOUT) -> Client:
    return Client(host=mokksy.base_url, timeout=timeout)


def chat(client: Client, model: str, messages: list[Message] = USER_HI, **kwargs: Any) -> ChatResponse:
    return client.chat(  # pyright: ignore[reportUnknownMemberType]
        model=model, messages=messages, stream=False, **kwargs
    )


def chat_stream(client: Client, model: str, **kwargs: Any) -> list[ChatResponse]:
    return list(
        client.chat(model=model, messages=USER_HI, stream=True, **kwargs)  # pyright: ignore[reportUnknownMemberType]
    )


@pytest.fixture
def model() -> str:
    return new_model("llama")


@pytest.fixture
def client(mokksy: MokksyClient) -> Iterator[Client]:
    with closing(ollama_at(mokksy)) as client:  # Client.__enter__ is untyped
        yield client


def test_chat_text(mokksy: MokksyClient, client: Client, model: str) -> None:
    # [PY-70, SRV-86]
    stub = mokksy.ollama.chat().model(model).user_message_contains("say hello").reply_text("Hello!")

    response = chat(client, model, [Message(role="user", content="Please say hello")])

    assert response.model == model
    assert response.message.content == "Hello!"
    assert response.done is True
    assert response.done_reason == "stop"
    stub.verify(times=1)


def test_chat_streams_ndjson_ending_in_done(mokksy: MokksyClient, client: Client, model: str) -> None:
    # [PY-70, SRV-86]
    stub = mokksy.ollama.chat().model(model).delay_between_chunks(0.005).reply_stream(["1", "2", "3"])

    parts = chat_stream(client, model)

    assert "".join(p.message.content or "" for p in parts) == "123"
    assert parts[-1].done is True
    stub.verify(times=1)


def test_overlapping_stubs_serve_their_own_stream_modes(mokksy: MokksyClient, client: Client, model: str) -> None:
    # [PY-70, SRV-60]
    options = {"temperature": 0.5}
    streaming = (
        mokksy.ollama.chat().model(model).user_message_contains("hi").temperature(0.5).reply_stream(["par", "ts"])
    )
    buffered = mokksy.ollama.chat().model(model).reply_text("whole")

    whole = chat(client, model, options=options)
    streamed = "".join(p.message.content or "" for p in chat_stream(client, model, options=options))
    # The SDK always sends `stream`, so omit it with a raw request, as Ollama itself streams by default.
    omitted = httpx.post(
        f"{mokksy.base_url}/api/chat",
        json={"model": model, "messages": [{"role": "user", "content": "hi"}], "options": options},
        timeout=SDK_TIMEOUT,
    )

    assert whole.message.content == "whole"
    assert streamed == "parts"
    assert omitted.status_code == 200
    assert omitted.headers["content-type"].startswith("application/x-ndjson")
    lines = omitted.text.strip().split("\n")
    assert "".join(json.loads(line)["message"]["content"] for line in lines) == "parts"
    buffered.verify(times=1)
    streaming.verify(times=2)


def test_chat_native_tool_call(mokksy: MokksyClient, client: Client, model: str) -> None:
    # [PY-70, SRV-86]
    stub = mokksy.ollama.chat().model(model).tool_call("get_weather", WEATHER).reply_tool_calls()

    message = chat(client, model).message

    assert message.tool_calls is not None
    assert message.tool_calls[0].function.name == "get_weather"
    assert dict(message.tool_calls[0].function.arguments) == WEATHER
    stub.verify(times=1)


def test_chat_streamed_tool_call_arrives_before_the_final_line(
    mokksy: MokksyClient, client: Client, model: str
) -> None:
    # [PY-70, SRV-86]
    stub = mokksy.ollama.chat().model(model).tool_call("get_weather", WEATHER).reply_stream([])

    parts = chat_stream(client, model)

    (call,) = next(p.message.tool_calls for p in parts if p.message.tool_calls)
    assert call.function.name == "get_weather"
    assert dict(call.function.arguments) == WEATHER
    assert parts[-1].done is True
    assert not parts[-1].message.tool_calls
    stub.verify(times=1)


def test_generate_text(mokksy: MokksyClient, client: Client, model: str) -> None:
    # [PY-70, SRV-86]
    stub = mokksy.ollama.generate().model(model).prompt_contains("sky").reply_text("Blue")

    response = client.generate(model=model, prompt="Why is the sky blue?", stream=False)

    assert response.response == "Blue"
    assert response.done is True
    stub.verify(times=1)


def test_generate_streams_ndjson_ending_in_done(mokksy: MokksyClient, client: Client, model: str) -> None:
    # [PY-70, SRV-86]
    stub = mokksy.ollama.generate().model(model).delay_between_chunks(0.005).reply_stream(["a", "b"])

    parts = list(client.generate(model=model, prompt="x", stream=True))

    assert "".join(p.response or "" for p in parts) == "ab"
    assert parts[-1].done is True
    stub.verify(times=1)


def test_embed(mokksy: MokksyClient, client: Client, model: str) -> None:
    # [PY-70, SRV-86]
    stub = mokksy.ollama.embed().model(model).input_contains("fox").reply_embeddings([0.25, 0.5], [0.75, 1])

    result = client.embed(model=model, input=["quick fox", "lazy fox"])

    assert [list(e) for e in result.embeddings] == [[0.25, 0.5], [0.75, 1]]
    stub.verify(times=1)


@pytest.mark.parametrize("status", [400, 404, 429, 500])
def test_http_error_becomes_response_error(mokksy: MokksyClient, client: Client, model: str, status: int) -> None:
    # [PY-70, PY-71, SRV-73, CLIENT-23]
    stub = mokksy.ollama.chat().model(model).reply_error(status, '{"error":"model not found"}')

    with pytest.raises(ollama.ResponseError) as raised:
        chat(client, model)

    assert raised.value.status_code == status
    assert raised.value.error == "model not found"
    stub.verify(times=1)


def test_reply_slower_than_the_client_timeout_raises_timeout_error(mokksy: MokksyClient, model: str) -> None:
    # [PY-70, PY-71, SRV-70]
    mokksy.ollama.chat().model(model).delay(SLOW_REPLY).reply_text("too late")

    with pytest.raises(httpx.TimeoutException), closing(ollama_at(mokksy, timeout=SHORT_TIMEOUT)) as client:
        chat(client, model)
