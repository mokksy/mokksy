import json
from collections.abc import Iterator

# google-genai does not wrap read timeouts, so they surface as httpx2 errors; httpx2 is its own dependency.
import httpx2
import pytest
from _helpers import SDK_TIMEOUT, SHORT_TIMEOUT, SLOW_REPLY, new_model
from google import genai
from google.genai import errors, types

from mokksy import GeminiFunctionCall, MokksyClient

WEATHER_CALL: GeminiFunctionCall = {"name": "get_weather", "args": {"city": "Tallinn"}}


def gemini_at(mokksy: MokksyClient, timeout: float = SDK_TIMEOUT) -> genai.Client:
    options = types.HttpOptions(
        base_url=mokksy.base_url,
        api_version="v1beta",
        timeout=int(timeout * 1000),
        retry_options=types.HttpRetryOptions(attempts=1),
    )
    return genai.Client(api_key="test-key", http_options=options)


def finish_reason(response: types.GenerateContentResponse) -> types.FinishReason | None:
    return response.candidates[0].finish_reason if response.candidates else None


def function_calls(response: types.GenerateContentResponse) -> list[tuple[str | None, dict[str, object] | None]]:
    return [(c.name, c.args) for c in response.function_calls or []]


# The SDK's `contents` union includes an optional-dependency type (PIL) that pyright strict reports as unknown;
# the ignores are confined to these wrappers.
def generate(
    client: genai.Client, model: str, contents: str, config: types.GenerateContentConfig | None = None
) -> types.GenerateContentResponse:
    return client.models.generate_content(  # pyright: ignore[reportUnknownMemberType]
        model=model, contents=contents, config=config
    )


def stream(client: genai.Client, model: str, contents: str) -> list[types.GenerateContentResponse]:
    chunks = client.models.generate_content_stream(  # pyright: ignore[reportUnknownMemberType]
        model=model, contents=contents
    )
    return list(chunks)


@pytest.fixture
def model() -> str:
    return new_model("gemini")


@pytest.fixture
def client(mokksy: MokksyClient) -> Iterator[genai.Client]:
    with gemini_at(mokksy) as client:
        yield client


def test_generate_content_text_finish_reason_and_matching(
    mokksy: MokksyClient, client: genai.Client, model: str
) -> None:
    # [PY-70, SRV-87, CLIENT-29]
    stub = (
        mokksy.gemini.generate(model)
        .temperature(0.5)
        .top_p(0.25)
        .top_k(40)
        .seed(42)
        .max_output_tokens(100)
        .system_message_contains("pirate")
        .user_message_contains("hello")
        .reply_text("Hello!")
    )

    config = types.GenerateContentConfig(
        system_instruction="Talk like a pirate", temperature=0.5, top_p=0.25, top_k=40, seed=42, max_output_tokens=100
    )

    response = generate(client, model, "say hello", config)

    assert response.text == "Hello!"
    assert finish_reason(response) == types.FinishReason.STOP
    assert response.model_version == model
    stub.verify(times=1)


def test_a_custom_finish_reason_surfaces_as_the_sdk_enum(
    mokksy: MokksyClient, client: genai.Client, model: str
) -> None:
    # [PY-70, SRV-87, CLIENT-29]
    stub = mokksy.gemini.generate(model).finish_reason("MAX_TOKENS").reply_text("Cut o")

    response = generate(client, model, "hi")

    assert finish_reason(response) == types.FinishReason.MAX_TOKENS
    stub.verify(times=1)


def test_streams_text_across_chunks_then_an_empty_chunk_with_the_finish_reason(
    mokksy: MokksyClient, client: genai.Client, model: str
) -> None:
    # [PY-70, SRV-87, CLIENT-29]
    stub = mokksy.gemini.generate(model).delay_between_chunks(0.005).reply_stream(["1", "2", "3"])

    parts = stream(client, model, "count")

    assert [p.text or "" for p in parts] == ["1", "2", "3", ""]
    assert [finish_reason(p) for p in parts] == [None, None, None, types.FinishReason.STOP]
    stub.verify(times=1)


def test_usage_metadata_counts_request_and_reply_words(mokksy: MokksyClient, client: genai.Client, model: str) -> None:
    # [PY-70, SRV-130, CLIENT-29]
    stub = mokksy.gemini.generate(model).reply_text("Hello there world")

    usage = generate(client, model, "say hello now").usage_metadata

    assert usage is not None
    assert (usage.prompt_token_count, usage.candidates_token_count, usage.total_token_count) == (3, 3, 6)
    stub.verify(times=1)


def test_generate_content_returns_function_calls_in_order(
    mokksy: MokksyClient, client: genai.Client, model: str
) -> None:
    # [PY-70, SRV-78, CLIENT-29]
    stub = mokksy.gemini.generate(model).reply_function_calls(WEATHER_CALL, {"name": "get_time"})

    response = generate(client, model, "weather?")

    assert function_calls(response) == [("get_weather", {"city": "Tallinn"}), ("get_time", {})]
    assert response.text is None
    assert finish_reason(response) == types.FinishReason.STOP
    stub.verify(times=1)


def test_a_stream_sends_the_function_call_in_its_final_chunk(
    mokksy: MokksyClient, client: genai.Client, model: str
) -> None:
    # [PY-70, SRV-78, CLIENT-29]
    stub = mokksy.gemini.generate(model).reply_stream(["Checking"], function_calls=[WEATHER_CALL])

    parts = stream(client, model, "weather?")

    assert [p.text for p in parts] == ["Checking", None]
    assert [finish_reason(p) for p in parts] == [None, types.FinishReason.STOP]
    assert [call for p in parts for call in function_calls(p)] == [("get_weather", {"city": "Tallinn"})]
    stub.verify(times=1)


def test_chat_sends_the_latest_user_message(mokksy: MokksyClient, client: genai.Client, model: str) -> None:
    # [PY-70, SRV-87, CLIENT-29]
    stub = mokksy.gemini.generate(model).user_message_contains("second").reply_text("2nd")
    chat = client.chats.create(
        model=model,
        history=[
            types.Content(role="user", parts=[types.Part(text="first")]),
            types.Content(role="model", parts=[types.Part(text="1st")]),
        ],
    )

    reply = chat.send_message("second")  # pyright: ignore[reportUnknownMemberType]

    assert reply.text == "2nd"
    stub.verify(times=1)


@pytest.mark.parametrize(
    ("status", "error_status", "error"),
    [
        (400, "INVALID_ARGUMENT", errors.ClientError),
        (429, "RESOURCE_EXHAUSTED", errors.ClientError),
        (500, "INTERNAL", errors.ServerError),
    ],
)
def test_http_error_becomes_sdk_exception(
    mokksy: MokksyClient,
    client: genai.Client,
    model: str,
    status: int,
    error_status: str,
    error: type[errors.APIError],
) -> None:
    # [PY-70, PY-71, SRV-73, CLIENT-29, CLIENT-23]
    stub = mokksy.gemini.generate(model).reply_error(
        status, json.dumps({"error": {"code": status, "message": "nope", "status": error_status}})
    )

    with pytest.raises(error) as raised:
        generate(client, model, "hi")

    assert raised.value.code == status
    assert raised.value.status == error_status
    assert raised.value.message == "nope"
    stub.verify(times=1)


def test_reply_slower_than_the_sdk_timeout_raises_timeout_error(mokksy: MokksyClient, model: str) -> None:
    # [PY-70, PY-71, SRV-70, CLIENT-29]
    mokksy.gemini.generate(model).delay(SLOW_REPLY).reply_text("too late")

    with pytest.raises(httpx2.TimeoutException), gemini_at(mokksy, timeout=SHORT_TIMEOUT) as client:
        generate(client, model, "hi")
