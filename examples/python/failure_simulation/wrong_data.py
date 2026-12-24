"""Snippet of the failure simulation page, run by `test_failure_simulation.py`."""

import httpx
from mokksy import MokksyServer

with MokksyServer.start() as mokksy:
    # snips-start: python_failure_simulation_wrong_data
    import json

    call = {"id": "call-1", "type": "function", "function": {"name": "get_weather", "arguments": '{"city":'}}
    message = {"role": "assistant", "content": None, "tool_calls": [call]}
    completion = {
        "id": "c", "object": "chat.completion", "created": 0, "model": "gpt-6-luna",
        "choices": [{"index": 0, "finish_reason": "tool_calls", "message": message}],
    }
    mokksy.openai.chat().model("gpt-6-luna").reply_error(200, json.dumps(completion))
    # snips-end: python_failure_simulation_wrong_data

    response = httpx.post(f"{mokksy.base_url}/v1/chat/completions", json={"model": "gpt-6-luna", "messages": []})
    assert response.json() == completion
