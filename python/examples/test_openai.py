import json
import math
from collections.abc import Iterator
from concurrent.futures import ThreadPoolExecutor

import openai
import pytest
from _helpers import SDK_TIMEOUT, SHORT_TIMEOUT, SLOW_REPLY, new_model
from openai import OpenAI
from openai.types.chat import ChatCompletionMessageParam

from mokksy import JsonValue, MokksyClient, MokksyError

USER_HI: list[ChatCompletionMessageParam] = [{"role": "user", "content": "hi"}]
WEATHER = {"city": "Tallinn"}


def openai_at(mokksy: MokksyClient, timeout: float = SDK_TIMEOUT) -> OpenAI:
    return OpenAI(base_url=f"{mokksy.base_url}/v1", api_key="test-key", max_retries=0, timeout=timeout)


@pytest.fixture
def model() -> str:
    return new_model("gpt")


@pytest.fixture
def client(mokksy: MokksyClient) -> Iterator[OpenAI]:
    with openai_at(mokksy) as client:
        yield client


def test_chat_completion_text_and_finish_reason(mokksy: MokksyClient, client: OpenAI, model: str) -> None:
    # [PY-70, SRV-80]
    stub = mokksy.openai.chat().model(model).user_message_contains("say hello").reply_text("Hello!")

    completion = client.chat.completions.create(model=model, messages=[{"role": "user", "content": "Please say hello"}])

    assert completion.model == model
    assert completion.choices[0].message.content == "Hello!"
    assert completion.choices[0].finish_reason == "stop"
    stub.verify(times=1)


def test_chat_completion_tool_call(mokksy: MokksyClient, client: OpenAI, model: str) -> None:
    # [PY-70, SRV-80, SRV-85]
    stub = mokksy.openai.chat().model(model).tool_call("get_weather", WEATHER).reply_tool_calls()

    choice = client.chat.completions.create(model=model, messages=USER_HI).choices[0]

    assert choice.message.tool_calls is not None
    call = choice.message.tool_calls[0]
    assert call.type == "function"
    assert call.function.name == "get_weather"
    assert json.loads(call.function.arguments) == WEATHER
    assert choice.finish_reason == "tool_calls"
    stub.verify(times=1)


def test_streams_text_and_a_usage_chunk(mokksy: MokksyClient, client: OpenAI, model: str) -> None:
    # [PY-70, SRV-80, SRV-81, SRV-130]
    stub = mokksy.openai.chat().model(model).delay_between_chunks(0.005).reply_stream(["1", "2", "3"])

    with client.chat.completions.with_streaming_response.create(
        model=model, messages=USER_HI, stream=True, stream_options={"include_usage": True}
    ) as response:
        assert response.headers["content-type"].startswith("text/event-stream")
        chunks = list(response.parse())

    assert "".join(c.choices[0].delta.content or "" for c in chunks if c.choices) == "123"
    usage = [c.usage for c in chunks if c.usage]
    assert [u.completion_tokens for u in usage] == [1]
    stub.verify(times=1)


def test_streams_two_tool_calls_the_sdk_assembles_from_deltas(mokksy: MokksyClient, client: OpenAI, model: str) -> None:
    # [PY-70, SRV-80, SRV-85]
    stub = (
        mokksy.openai.chat()
        .model(model)
        .tool_call("get_weather", WEATHER)
        .tool_call("get_time", {"zone": "EET"})
        .reply_stream([])
    )

    with client.chat.completions.stream(model=model, messages=USER_HI) as stream:
        choice = stream.get_final_completion().choices[0]

    calls = [
        (c.function.name, json.loads(c.function.arguments))
        for c in choice.message.tool_calls or []
        if c.type == "function"
    ]
    assert calls == [("get_weather", WEATHER), ("get_time", {"zone": "EET"})]
    assert choice.finish_reason == "tool_calls"
    stub.verify(times=1)


@pytest.mark.parametrize(
    ("status", "error_type", "error"),
    [
        (429, "rate_limit_error", openai.RateLimitError),
        (400, "invalid_request_error", openai.BadRequestError),
        (500, "server_error", openai.InternalServerError),
    ],
)
def test_http_error_becomes_sdk_exception(
    mokksy: MokksyClient,
    client: OpenAI,
    model: str,
    status: int,
    error_type: str,
    error: type[openai.APIStatusError],
) -> None:
    # [PY-70, PY-71, SRV-73, CLIENT-23]
    stub = (
        mokksy.openai.chat()
        .model(model)
        .reply_error(status, json.dumps({"error": {"message": "nope", "type": error_type}}))
    )

    with pytest.raises(error) as raised:
        client.chat.completions.create(model=model, messages=USER_HI)

    assert raised.value.status_code == status
    assert raised.value.type == error_type
    stub.verify(times=1)


def test_reply_slower_than_the_sdk_timeout_raises_timeout_error(mokksy: MokksyClient, model: str) -> None:
    # [PY-70, PY-71, SRV-70]
    mokksy.openai.chat().model(model).delay(SLOW_REPLY).reply_text("too late")

    with pytest.raises(openai.APITimeoutError), openai_at(mokksy, timeout=SHORT_TIMEOUT) as client:
        client.chat.completions.create(model=model, messages=USER_HI)


def test_embeddings_sdk_default_base64(mokksy: MokksyClient, client: OpenAI, model: str) -> None:
    # [PY-70, SRV-82]
    stub = mokksy.openai.embeddings().model(model).input_contains("fox").reply_embeddings([0.25, 0.5], [0.75, 1])

    result = client.embeddings.create(model=model, input=["quick fox", "lazy fox"])

    assert [d.embedding for d in result.data] == [[0.25, 0.5], [0.75, 1]]
    stub.verify(times=1)


def test_embeddings_as_floats(mokksy: MokksyClient, client: OpenAI, model: str) -> None:
    # [PY-70, SRV-82]
    stub = mokksy.openai.embeddings().model(model).reply_embeddings([0.25, 0.5])

    result = client.embeddings.create(model=model, input="fox", encoding_format="float")

    assert result.data[0].embedding == [0.25, 0.5]
    stub.verify(times=1)


@pytest.mark.parametrize(
    ("embeddings", "error"),
    [
        ([[math.nan]], ValueError),  # refused by the client before any admin request
        ([[math.inf]], ValueError),
        ([[-math.inf]], ValueError),
        ([[1e100]], MokksyError),  # finite in Python, rejected by the server as not an f32
        ([1], MokksyError),  # a vector must be an array
    ],
)
def test_invalid_embedding_vectors_are_rejected_at_registration(
    mokksy: MokksyClient, embeddings: JsonValue, error: type[Exception]
) -> None:
    # [PY-70, PY-43, PY-71, SRV-82]
    with pytest.raises(error) as raised:
        mokksy.register(
            {
                "method": "POST",
                "path": "/v1/embeddings",
                "respond": {"kind": "openai.embeddings", "embeddings": embeddings},
            }
        )

    if error is MokksyError:
        assert "finite f32" in str(raised.value)


def test_moderation(mokksy: MokksyClient, client: OpenAI, model: str) -> None:
    # [PY-70, SRV-82]
    stub = (
        mokksy.openai.moderation()
        .model(model)
        .input_contains("some")
        .category("violence", 0.9, ["text", "image"])
        .reply_flagged(True)
    )

    (result,) = client.moderations.create(model=model, input="some text").results

    assert result.flagged is True
    assert result.categories.violence is True
    assert result.category_scores.violence == 0.9
    assert result.category_applied_input_types.violence == ["text", "image"]
    stub.verify(times=1)


def test_responses(mokksy: MokksyClient, client: OpenAI, model: str) -> None:
    # [PY-70, SRV-82, SRV-130]
    stub = (
        mokksy.openai.responses()
        .model(model)
        .instructions_contains("pirate")
        .input_contains("hello")
        .reply_text("Arr!")
    )

    response = client.responses.create(model=model, instructions="Talk like a pirate", input="hello")

    assert response.output_text == "Arr!"
    assert response.status == "completed"
    assert response.usage is not None
    assert (response.usage.input_tokens, response.usage.output_tokens) == (5, 1)
    stub.verify(times=1)


def test_responses_stream_and_buffered_stubs_coexist_for_the_same_model(
    mokksy: MokksyClient, client: OpenAI, model: str
) -> None:
    # [PY-70, SRV-79]
    buffered = mokksy.openai.responses().model(model).input_contains("hello").reply_text("Hello!")
    streamed = mokksy.openai.responses().model(model).reply_stream(["Ar", "r!"])

    assert client.responses.create(model=model, input="hello").output_text == "Hello!"
    assert client.responses.create(model=model, input="hello", stream=False).output_text == "Hello!"
    with client.responses.stream(model=model, input="hello") as stream:
        deltas = [e.delta for e in stream if e.type == "response.output_text.delta"]
        final = stream.get_final_response()

    assert deltas == ["Ar", "r!"]
    assert final.output_text == "Arr!"
    buffered.verify(times=2)
    streamed.verify(times=1)


def test_responses_tool_calls_buffered_and_streamed(mokksy: MokksyClient, client: OpenAI, model: str) -> None:
    # [PY-70, SRV-79, SRV-85, CLIENT-24]
    mokksy.openai.responses().model(model).tool_call("get_weather", WEATHER).reply_tool_calls()
    mokksy.openai.responses().model(model).tool_call("get_weather", WEATHER).reply_stream(["Checking"])

    buffered = client.responses.create(model=model, input="weather?")
    with client.responses.stream(model=model, input="weather?") as stream:
        streamed = stream.get_final_response()

    assert [o.type for o in buffered.output] == ["function_call"]
    assert streamed.output_text == "Checking"
    for response in (buffered, streamed):
        call = response.output[-1]
        assert call.type == "function_call"
        assert call.name == "get_weather"
        assert json.loads(call.arguments) == WEATHER
        assert call.call_id


def test_scopes_keep_identical_stubs_apart(mokksy_server: MokksyClient, model: str) -> None:
    # [PY-70, CLIENT-50, SRV-101, CLIENT-31]
    with mokksy_server.scope() as a, mokksy_server.scope() as b:
        stub_a = a.openai.chat().model(model).header("authorization", "Bearer test-key").reply_text("A")
        b.openai.chat().model(model).reply_text("B")

        def ask(scope: MokksyClient) -> str | None:
            with openai_at(scope) as client:
                return client.chat.completions.create(model=model, messages=USER_HI).choices[0].message.content

        with ThreadPoolExecutor(max_workers=2) as pool:
            answers = [f.result() for f in [pool.submit(ask, a), pool.submit(ask, b)]]

        assert answers == ["A", "B"]
        stub_a.verify(times=1)
        a.verify_no_unexpected_requests()
        b.verify_no_unexpected_requests()
