"""Snippets of the clients page, run top to bottom by `test_clients.py`."""

import threading
import time

import httpx
from mokksy import MokksyServer

mokksy = MokksyServer.start()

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

received: list[str] = []


def read_live() -> None:
    """The client under test: retries until the stub below exists, then reads to the end."""
    deadline = time.monotonic() + 5
    while time.monotonic() < deadline:
        reply = httpx.post(f"{mokksy.base_url}/live")
        if reply.is_success:
            received.append(reply.text)
            return
        time.sleep(0.02)


reader = threading.Thread(target=read_live)
reader.start()

# snips-start: clients_live_python
mokksy.stream("/live").reply_live()
# your client sends POST /live and starts reading, then:
live = mokksy.await_live_stream("/live", 5)
live.chunk("hello")
live.close()
# snips-end: clients_live_python

reader.join(5)
assert "data: hello" in received[0]
mokksy.close()
