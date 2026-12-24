import json
from collections.abc import Iterator
from typing import cast

import anthropic
import pytest
from _helpers import SDK_TIMEOUT, SHORT_TIMEOUT, SLOW_REPLY, new_model
from anthropic import Anthropic
from anthropic.types import MessageParam, TextBlock, TextBlockParam, ToolUseBlock

from mokksy import MokksyClient

SYSTEM: list[TextBlockParam] = [{"type": "text", "text": "Talk like a pirate", "cache_control": {"type": "ephemeral"}}]
USER_HI: list[MessageParam] = [{"role": "user", "content": "hi"}]
WEATHER = {"city": "Tallinn"}


def anthropic_at(mokksy: MokksyClient, timeout: float = SDK_TIMEOUT) -> Anthropic:
    return Anthropic(base_url=mokksy.base_url, api_key="test-key", max_retries=0, timeout=timeout)


@pytest.fixture
def model() -> str:
    return new_model("claude")


@pytest.fixture
def client(mokksy: MokksyClient) -> Iterator[Anthropic]:
    with anthropic_at(mokksy) as client:
        yield client


def test_message_text_stop_reason_output_tokens_and_model_echo(
    mokksy: MokksyClient, client: Anthropic, model: str
) -> None:
    # [PY-70, SRV-84]
    stub = mokksy.anthropic.messages().model(model).user_message_contains("say hello").reply_text("Hello there world")

    message = client.messages.create(
        model=model, max_tokens=100, messages=[{"role": "user", "content": "Please say hello"}]
    )

    (block,) = message.content
    assert isinstance(block, TextBlock)
    assert block.text == "Hello there world"
    assert message.stop_reason == "end_turn"
    assert message.model == model
    assert message.usage.output_tokens == 3
    stub.verify(times=1)


def test_system_prompt_temperature_and_max_tokens_matchers_accept_the_sdk_request(
    mokksy: MokksyClient, client: Anthropic, model: str
) -> None:
    # [PY-70, SRV-84]
    stub = (
        mokksy.anthropic.messages()
        .model(model)
        .system_message_contains("pirate")
        .temperature(0.5)
        .max_output_tokens(77)
        .reply_text("Arr!")
    )

    message = client.messages.create(
        model=model,
        system=SYSTEM,
        extra_body={"temperature": 0.5},  # anthropic 2.17 dropped the typed `temperature` parameter
        max_tokens=77,
        messages=USER_HI,
    )

    (block,) = message.content
    assert isinstance(block, TextBlock)
    assert block.text == "Arr!"
    stub.verify(times=1)


def test_custom_finish_reason_becomes_stop_reason(mokksy: MokksyClient, client: Anthropic, model: str) -> None:
    # [PY-70, SRV-84]
    stub = mokksy.anthropic.messages().model(model).finish_reason("max_tokens").reply_text("cut o")

    message = client.messages.create(model=model, max_tokens=100, messages=USER_HI)

    assert message.stop_reason == "max_tokens"
    stub.verify(times=1)


def test_tool_call(mokksy: MokksyClient, client: Anthropic, model: str) -> None:
    # [PY-70, SRV-84, SRV-85]
    stub = mokksy.anthropic.messages().model(model).tool_call("get_weather", WEATHER).reply_tool_calls()

    message = client.messages.create(model=model, max_tokens=100, messages=USER_HI)

    assert message.stop_reason == "tool_use"
    (block,) = message.content
    assert isinstance(block, ToolUseBlock)
    assert (block.name, block.input) == ("get_weather", WEATHER)
    stub.verify(times=1)


def test_streams_text_deltas_and_final_usage(mokksy: MokksyClient, client: Anthropic, model: str) -> None:
    # [PY-70, SRV-84, SRV-130]
    stub = mokksy.anthropic.messages().model(model).delay_between_chunks(0.005).reply_stream(["1", "2", "3"])

    with client.messages.stream(model=model, max_tokens=100, messages=USER_HI) as stream:
        deltas = list(stream.text_stream)
        message = stream.get_final_message()

    assert deltas == ["1", "2", "3"]
    assert [b.text for b in message.content if isinstance(b, TextBlock)] == ["123"]
    assert message.stop_reason == "end_turn"
    assert message.usage.output_tokens == 1
    stub.verify(times=1)


def test_streams_text_then_a_tool_call(mokksy: MokksyClient, client: Anthropic, model: str) -> None:
    # [PY-70, SRV-84, SRV-85]
    stub = mokksy.anthropic.messages().model(model).tool_call("get_weather", WEATHER).reply_stream(["Let me ", "check"])

    with client.messages.stream(model=model, max_tokens=100, messages=USER_HI) as stream:
        message = stream.get_final_message()

    text, call = message.content
    assert isinstance(text, TextBlock)
    assert isinstance(call, ToolUseBlock)
    assert text.text == "Let me check"
    assert (call.name, call.input) == ("get_weather", WEATHER)
    assert message.stop_reason == "tool_use"
    stub.verify(times=1)


def test_streams_two_tool_calls_the_sdk_assembles_from_input_json_delta(
    mokksy: MokksyClient, client: Anthropic, model: str
) -> None:
    # [PY-70, SRV-84, SRV-85]
    stub = (
        mokksy.anthropic.messages()
        .model(model)
        .tool_call("get_weather", WEATHER)
        .tool_call("get_time", {"zone": "EET"})
        .reply_stream([])
    )

    with client.messages.stream(model=model, max_tokens=100, messages=USER_HI) as stream:
        message = stream.get_final_message()

    calls = [(b.name, b.input) for b in message.content if isinstance(b, ToolUseBlock)]
    assert calls == [("get_weather", WEATHER), ("get_time", {"zone": "EET"})]
    assert message.stop_reason == "tool_use"
    stub.verify(times=1)


@pytest.mark.parametrize(
    ("status", "error_type", "error"),
    [
        (429, "rate_limit_error", anthropic.RateLimitError),
        (400, "invalid_request_error", anthropic.BadRequestError),
        (500, "api_error", anthropic.InternalServerError),
        (529, "overloaded_error", anthropic.OverloadedError),
    ],
)
def test_http_error_becomes_sdk_exception(
    mokksy: MokksyClient,
    client: Anthropic,
    model: str,
    status: int,
    error_type: str,
    error: type[anthropic.APIStatusError],
) -> None:
    # [PY-70, PY-71, SRV-73, CLIENT-23]
    stub = (
        mokksy.anthropic.messages()
        .model(model)
        .reply_error(status, json.dumps({"type": "error", "error": {"type": error_type, "message": "nope"}}))
    )

    with pytest.raises(error) as raised:
        client.messages.create(model=model, max_tokens=100, messages=USER_HI)

    assert raised.value.status_code == status
    body = cast("dict[str, dict[str, str]]", raised.value.body)
    assert body["error"]["type"] == error_type
    stub.verify(times=1)


def test_reply_slower_than_the_sdk_timeout_raises_timeout_error(mokksy: MokksyClient, model: str) -> None:
    # [PY-70, PY-71, SRV-70]
    mokksy.anthropic.messages().model(model).delay(SLOW_REPLY).reply_text("too late")

    with pytest.raises(anthropic.APITimeoutError), anthropic_at(mokksy, timeout=SHORT_TIMEOUT) as client:
        client.messages.create(model=model, max_tokens=100, messages=USER_HI)
