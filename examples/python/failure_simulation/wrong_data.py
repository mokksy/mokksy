"""Snippet of the failure simulation page, run by `test_failure_simulation.py`."""

import httpx
from mokksy import JsonValue, Mokksy

with Mokksy.start() as mokksy:
    # snips-start: python_failure_simulation_wrong_data
    call: JsonValue = {"id": "call-1", "type": "function", "function": {"name": "get_weather", "arguments": '{"city":'}}
    message: JsonValue = {"role": "assistant", "content": None, "tool_calls": [call]}
    completion: dict[str, JsonValue] = {
        "id": "c", "object": "chat.completion", "created": 0, "model": "gpt-6-luna",
        "choices": [{"index": 0, "finish_reason": "tool_calls", "message": message}],
    }
    mokksy.post("/v1/chat/completions").body("/model", "gpt-6-luna").reply_json(completion)
    # snips-end: python_failure_simulation_wrong_data

    response = httpx.post(f"{mokksy.base_url}/v1/chat/completions", json={"model": "gpt-6-luna", "messages": []})
    assert response.json() == completion
