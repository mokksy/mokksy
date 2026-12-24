"""Snippets of the clients page, run top to bottom by `test_clients.py`."""

from concurrent.futures import ThreadPoolExecutor
import time

import httpx
from mokksy import MokksyClient

def run(mokksy: MokksyClient) -> None:
    # snips-start: clients_errors_python
    import json

    error = {"message": "Rate limit reached", "type": "rate_limit_error"}
    mokksy.openai.chat().user_message_contains("boom").reply_error(429, json.dumps({"error": error}))
    # snips-end: clients_errors_python

    question = {"model": "gpt-6-luna", "messages": [{"role": "user", "content": "boom"}]}
    response = httpx.post(f"{mokksy.base_url}/v1/chat/completions", json=question)
    assert (response.status_code, response.json()) == (429, {"error": error})

    # snips-start: clients_raw_python
    mokksy.register({"method": "GET", "path": "/ping", "respond": {"kind": "raw", "body": "pong"}})
    # snips-end: clients_raw_python

    assert httpx.get(f"{mokksy.base_url}/ping").text == "pong"

    # snips-start: clients_stream_python
    from mokksy import StreamScript

    mokksy.stream("/events").reply_script(
        StreamScript()
        .chunk("hello")
        .error("upstream failed", delay=0.2)
        .abort(delay=0.05)
    )
    # snips-end: clients_stream_python

    try:
        httpx.post(f"{mokksy.base_url}/events")
    except httpx.RemoteProtocolError:
        pass
    else:
        raise AssertionError("the script should drop the connection")

    def read_live() -> str:
        """Poll until the stub exists, then read the stream to the end."""
        deadline = time.monotonic() + 5
        while time.monotonic() < deadline:
            reply = httpx.post(f"{mokksy.base_url}/live")
            if reply.is_success:
                return reply.text
            assert reply.status_code == 404
            time.sleep(0.02)
        raise AssertionError("the live stub did not answer")

    with ThreadPoolExecutor(max_workers=1) as executor:
        reader = executor.submit(read_live)
        # snips-start: clients_live_python
        mokksy.stream("/live").reply_live()
        # your client sends POST /live and starts reading, then:
        live = mokksy.await_live_stream("/live", 5)
        live.chunk("hello")
        live.close()
        # snips-end: clients_live_python
        assert "data: hello" in reader.result()
