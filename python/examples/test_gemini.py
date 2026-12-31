import json
from collections.abc import Iterator

# google-genai does not wrap read timeouts, so they surface as httpx2 errors; httpx2 is its own dependency.
import httpx2
import pytest
from _helpers import SDK_TIMEOUT, SHORT_TIMEOUT, SLOW_REPLY, new_model
from google import genai
from google.genai import errors, types
from google.oauth2.credentials import Credentials

from mokksy import Gemini, MokksyScope, SafetyRating, ToolCall

WEATHER = {"city": "Tallinn"}


def gemini_at(mokksy: MokksyScope, timeout: float = SDK_TIMEOUT) -> genai.Client:
    options = types.HttpOptions(
        base_url=mokksy.base_url,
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
def client(mokksy: MokksyScope) -> Iterator[genai.Client]:
    with gemini_at(mokksy) as client:
        yield client


def test_generate_content_text_finish_reason_and_matching(
    mokksy: MokksyScope, client: genai.Client, model: str
) -> None:
    # [PY-70, GEMINI-3, GEMINI-1]
    stub = (
        mokksy.gemini.generate_content()
        .model(model)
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


def test_a_custom_finish_reason_surfaces_as_the_sdk_enum(mokksy: MokksyScope, client: genai.Client, model: str) -> None:
    # [PY-70, GEMINI-3, GEMINI-1]
    stub = mokksy.gemini.generate_content().model(model).reply_text("Cut o", finish_reason="MAX_TOKENS")

    response = generate(client, model, "hi")

    assert finish_reason(response) == types.FinishReason.MAX_TOKENS
    stub.verify(times=1)


def test_streams_text_across_chunks_then_an_empty_chunk_with_the_finish_reason(
    mokksy: MokksyScope, client: genai.Client, model: str
) -> None:
    # [PY-70, GEMINI-3, GEMINI-1]
    stub = mokksy.gemini.generate_content().model(model).reply_stream(["1", "2", "3"], chunk_delay=0.005)

    parts = stream(client, model, "count")

    assert [p.text or "" for p in parts] == ["1", "2", "3", ""]
    assert [finish_reason(p) for p in parts] == [None, None, None, types.FinishReason.STOP]
    stub.verify(times=1)


def test_usage_metadata_counts_request_and_reply_words(mokksy: MokksyScope, client: genai.Client, model: str) -> None:
    # [PY-70, SRV-130, GEMINI-1]
    stub = mokksy.gemini.generate_content().model(model).reply_text("Hello there world")

    usage = generate(client, model, "say hello now").usage_metadata

    assert usage is not None
    assert (usage.prompt_token_count, usage.candidates_token_count, usage.total_token_count) == (3, 3, 6)
    stub.verify(times=1)


def test_generate_content_returns_function_calls_in_order(
    mokksy: MokksyScope, client: genai.Client, model: str
) -> None:
    # [PY-70, GEMINI-4, GEMINI-1]
    stub = (
        mokksy.gemini.generate_content()
        .model(model)
        .reply(tool_call=(ToolCall("get_weather", WEATHER), ToolCall("get_time")))
    )

    response = generate(client, model, "weather?")

    assert function_calls(response) == [("get_weather", {"city": "Tallinn"}), ("get_time", {})]
    assert response.text is None
    assert finish_reason(response) == types.FinishReason.STOP
    stub.verify(times=1)


def test_a_stream_sends_the_function_call_in_its_final_chunk(
    mokksy: MokksyScope, client: genai.Client, model: str
) -> None:
    # [PY-70, GEMINI-4, GEMINI-1]
    stub = (
        mokksy.gemini.generate_content()
        .model(model)
        .reply_stream(["Checking"], tool_call=ToolCall("get_weather", WEATHER))
    )

    parts = stream(client, model, "weather?")

    assert [p.text for p in parts] == ["Checking", None]
    assert [finish_reason(p) for p in parts] == [None, types.FinishReason.STOP]
    assert [call for p in parts for call in function_calls(p)] == [("get_weather", {"city": "Tallinn"})]
    stub.verify(times=1)


def test_chat_sends_the_latest_user_message(mokksy: MokksyScope, client: genai.Client, model: str) -> None:
    # [PY-70, GEMINI-3, GEMINI-1]
    stub = mokksy.gemini.generate_content().model(model).user_message_contains("second").reply_text("2nd")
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
    mokksy: MokksyScope,
    client: genai.Client,
    model: str,
    status: int,
    error_status: str,
    error: type[errors.APIError],
) -> None:
    # [PY-70, PY-71, SRV-73, GEMINI-1, CLIENT-23]
    stub = mokksy.gemini.generate_content().model(model).reply_error(status, message="nope", type=error_status)

    with pytest.raises(error) as raised:
        generate(client, model, "hi")

    assert raised.value.code == status
    assert raised.value.status == error_status
    assert raised.value.message == "nope"
    stub.verify(times=1)


def test_reply_slower_than_the_sdk_timeout_raises_timeout_error(mokksy: MokksyScope, model: str) -> None:
    # [PY-70, PY-71, SRV-70, GEMINI-1]
    mokksy.gemini.generate_content().model(model).reply_text("too late", delay=SLOW_REPLY)

    with pytest.raises(httpx2.TimeoutException), gemini_at(mokksy, timeout=SHORT_TIMEOUT) as client:
        generate(client, model, "hi")


def vertex_at(mokksy: MokksyScope) -> genai.Client:
    options = types.HttpOptions(base_url=mokksy.base_url, retry_options=types.HttpRetryOptions(attempts=1))
    credentials = Credentials("dummy")  # pyright: ignore[reportUnknownMemberType]
    return genai.Client(
        vertexai=True, project="test-project", location="us-central1", credentials=credentials, http_options=options
    )


@pytest.fixture(params=["developer", "vertex"])
def variant(request: pytest.FixtureRequest, mokksy: MokksyScope) -> Iterator[tuple[Gemini, genai.Client]]:
    """The stubs and the official client of one Gemini variant."""
    vertex = request.param == "vertex"
    stubs = mokksy.gemini.vertex("test-project", "us-central1") if vertex else mokksy.gemini
    with vertex_at(mokksy) if vertex else gemini_at(mokksy) as client:
        yield stubs, client


def test_function_result_selects_the_follow_up_reply(variant: tuple[Gemini, genai.Client], model: str) -> None:
    # [PY-70, GEMINI-10, GEMINI-2]
    stubs, client = variant
    stubs.generate_content().model(model).reply(tool_call=ToolCall("get_weather", WEATHER))
    follow_up = stubs.generate_content().model(model).tool_result("get_weather").tool_result_contains("sunny")
    follow_up.reply_text("It is sunny.")
    chat = client.chats.create(model=model)

    first = chat.send_message("weather?")  # pyright: ignore[reportUnknownMemberType]
    result = types.Part.from_function_response(name="get_weather", response={"sky": "sunny"})
    second = chat.send_message(result)  # pyright: ignore[reportUnknownMemberType]

    assert function_calls(first) == [("get_weather", {"city": "Tallinn"})]
    assert second.text == "It is sunny."


def test_structured_output_usage_safety_and_parts(variant: tuple[Gemini, genai.Client], model: str) -> None:
    # [PY-70, GEMINI-10, GEMINI-6, GEMINI-8, GEMINI-2]
    stubs, client = variant
    (
        stubs.generate_content()
        .model(model)
        .body("/generationConfig/responseMimeType", "application/json")
        .reply_text(
            '{"city": "Tallinn"}',
            usage={"cachedContentTokenCount": 2, "thoughtsTokenCount": 12},
            finish_reason="SAFETY",
            safety_rating=SafetyRating("HARM_CATEGORY_HARASSMENT", "HIGH"),
            part={"inlineData": {"mimeType": "image/png", "data": "AA=="}, "thoughtSignature": "c2ln"},
        )
    )

    response = generate(
        client, model, "say hello now", types.GenerateContentConfig(response_mime_type="application/json")
    )

    assert response.candidates and response.candidates[0].content and response.candidates[0].content.parts
    image, text = response.candidates[0].content.parts
    assert json.loads(text.text or "") == {"city": "Tallinn"}
    assert image.inline_data and image.inline_data.mime_type == "image/png"
    assert image.thought_signature == b"sig"  # base64 `c2ln`
    assert finish_reason(response) == types.FinishReason.SAFETY
    ratings = response.candidates[0].safety_ratings
    assert ratings and ratings[0].probability == types.HarmProbability.HIGH
    assert response.usage_metadata and response.usage_metadata.thoughts_token_count == 12
    assert response.usage_metadata.cached_content_token_count == 2


def test_blocked_prompt_has_no_candidates(variant: tuple[Gemini, genai.Client], model: str) -> None:
    # [PY-70, GEMINI-10, GEMINI-7, GEMINI-2]
    stubs, client = variant
    stubs.generate_content().model(model).reply(block_reason="SAFETY")
    stubs.generate_content().model(model).reply_stream([], block_reason="PROHIBITED_CONTENT")

    buffered = generate(client, model, "hi")
    streamed = stream(client, model, "hi")

    assert not buffered.candidates and buffered.prompt_feedback
    assert buffered.prompt_feedback.block_reason == types.BlockedReason.SAFETY
    assert [(c.candidates, c.prompt_feedback and c.prompt_feedback.block_reason) for c in streamed] == [
        (None, types.BlockedReason.PROHIBITED_CONTENT)
    ]


def test_count_tokens(variant: tuple[Gemini, genai.Client], model: str) -> None:
    # [PY-70, GEMINI-10, GEMINI-2]
    stubs, client = variant
    stubs.count_tokens().model(model).reply(1234)

    counted = client.models.count_tokens(model=model, contents="hi")  # pyright: ignore[reportUnknownMemberType]
    assert counted.total_tokens == 1234


@pytest.mark.parametrize("inputs", [["first"], ["first", "second"]])
def test_embed_content(variant: tuple[Gemini, genai.Client], inputs: list[str]) -> None:
    # [PY-70, GEMINI-11, GEMINI-9, GEMINI-2]
    stubs, client = variant
    # other ids are either multimodal, which merges a list into one input, or call `:predict` on Vertex AI
    model = new_model("gemini-embedding-001")
    vectors = [[float(i), 0.5] for i in range(len(inputs))]
    stub = (
        stubs.embed_content().model(model).task_type("RETRIEVAL_QUERY").output_dimensionality(2).input_contains("first")
    )
    stub.reply_embeddings(vectors[0], *vectors[1:])

    response = client.models.embed_content(  # pyright: ignore[reportUnknownMemberType]
        model=model,
        contents=[*inputs],
        config=types.EmbedContentConfig(task_type="RETRIEVAL_QUERY", output_dimensionality=2),
    )

    assert [e.values for e in response.embeddings or []] == vectors


def test_embed_error_beats_a_reply_with_the_same_filters(variant: tuple[Gemini, genai.Client]) -> None:
    # [PY-70, GEMINI-11, GEMINI-2]
    stubs, client = variant
    model = new_model("gemini-embedding-001")
    stubs.embed_content().model(model).task_type("RETRIEVAL_QUERY").reply_embeddings([1.0])
    stubs.embed_content().model(model).task_type("RETRIEVAL_QUERY").reply_error(400, message="nope")

    with pytest.raises(errors.ClientError):
        client.models.embed_content(  # pyright: ignore[reportUnknownMemberType]
            model=model, contents="hi", config=types.EmbedContentConfig(task_type="RETRIEVAL_QUERY")
        )


def test_a_text_embedding_model_calls_predict(mokksy: MokksyScope) -> None:
    # [PY-70, GEMINI-11, GEMINI-9, GEMINI-2]
    model = new_model("text-embedding-005")
    stub = mokksy.gemini.vertex("test-project", "us-central1").embed_content().model(model)
    stub.task_type("RETRIEVAL_QUERY").output_dimensionality(2).reply_embeddings([0.0, 0.5], [1.0, 0.5])

    with vertex_at(mokksy) as client:
        response = client.models.embed_content(  # pyright: ignore[reportUnknownMemberType]
            model=model,
            contents=["first", "second"],
            config=types.EmbedContentConfig(task_type="RETRIEVAL_QUERY", output_dimensionality=2),
        )

    assert [e.values for e in response.embeddings or []] == [[0.0, 0.5], [1.0, 0.5]]
