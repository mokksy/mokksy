# snips-start: python_home_streaming_response
import httpx
from mokksy import MokksyServer

with MokksyServer.start() as mokksy:
    mokksy.register({
        "method": "GET",
        "path": "/stream",
        "respond": {
            "kind": "stream",
            "framing": "raw",
            "steps": [{"action": "chunk", "data": "Hello"}, {"action": "chunk", "data": " World", "delayMs": 50}],
        },
    })
    with httpx.stream("GET", f"{mokksy.base_url}/stream") as response:
        response.raise_for_status()
        assert "".join(response.iter_text()) == "Hello World"
# snips-end: python_home_streaming_response
