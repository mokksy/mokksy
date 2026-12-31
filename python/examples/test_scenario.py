"""The scenario every client runs, with the official OpenAI SDK."""

import json

import openai
import pytest
from _helpers import SDK_TIMEOUT

from mokksy import MokksyScope, OpenAIChatStub, ToolCall


def test_rate_limited_once_then_answers_and_calls_a_tool_for_another_prompt(mokksy: MokksyScope) -> None:
    # [CLIENT-116]
    def tallinn() -> OpenAIChatStub:
        return mokksy.openai.chat().model("gpt-4o").user_message_contains("Tallinn")

    tallinn().once().reply_error(429, message="Slow down", retry_after=1)
    answer = tallinn().reply_text("Snowy")
    mokksy.openai.chat().model("gpt-4o").user_message_contains("weather").reply(
        tool_call=ToolCall("get_weather", {"city": "Tallinn"})
    )

    with openai.OpenAI(
        base_url=f"{mokksy.base_url}/v1", api_key="test-key", max_retries=0, timeout=SDK_TIMEOUT
    ) as client:

        def ask(content: str):
            completion = client.chat.completions.create(model="gpt-4o", messages=[{"role": "user", "content": content}])
            return completion.choices[0].message

        with pytest.raises(openai.RateLimitError) as limited:
            ask("How is Tallinn?")
        assert limited.value.response.headers["retry-after"] == "1"
        assert limited.value.body == {"message": "Slow down", "type": "rate_limit_error", "param": None, "code": None}
        assert ask("How is Tallinn?").content == "Snowy"
        (call,) = ask("What is the weather?").tool_calls or []

    assert call.type == "function"
    assert call.function.name == "get_weather"
    assert json.loads(call.function.arguments) == {"city": "Tallinn"}
    answer.verify(1)
