import runpy
from pathlib import Path

import httpx
import pytest
from mokksy import MokksyClient


# [CLIENT-21, SRV-70]
# snips-start: failure_simulation_delay
def test_delay(mokksy: MokksyClient) -> None:
    mokksy.stub("GET", "/slow").delay(2).reply_text("eventually-ok")

    with pytest.raises(httpx.ReadTimeout):
        httpx.get(f"{mokksy.base_url}/slow", timeout=0.2)
# snips-end: failure_simulation_delay


# [SRV-75]
# snips-start: failure_simulation_chunks
def test_delayed_chunks(mokksy: MokksyClient) -> None:
    mokksy.register({
        "method": "GET",
        "path": "/slow-stream",
        "respond": {"kind": "stream", "framing": "raw", "steps": [{"action": "chunk", "data": "first\n"}, {"action": "chunk", "data": "second\n", "delayMs": 500}]},
    })

    assert httpx.get(f"{mokksy.base_url}/slow-stream").text == "first\nsecond\n"
# snips-end: failure_simulation_chunks


# [SRV-76]
# snips-start: failure_simulation_hang
def test_hanging_stream(mokksy: MokksyClient) -> None:
    mokksy.register({"method": "GET", "path": "/never-finishes", "respond": {"kind": "live", "framing": "sse"}})

    with pytest.raises(httpx.ReadTimeout):
        httpx.get(f"{mokksy.base_url}/never-finishes", timeout=0.5)
# snips-end: failure_simulation_hang


# [SRV-72, SRV-73]
# snips-start: failure_simulation_rate_limit
def test_rate_limit(mokksy: MokksyClient) -> None:
    mokksy.stub("POST", "/payments").reply_json({"error": "rate_limited"}, status=429, headers={"Retry-After": "30"})

    response = httpx.post(f"{mokksy.base_url}/payments")

    assert response.status_code == 429
    assert response.headers["Retry-After"] == "30"
# snips-end: failure_simulation_rate_limit


# [SRV-76, SRV-145]
# snips-start: failure_simulation_malformed
def test_malformed_sse(mokksy: MokksyClient) -> None:
    mokksy.register({
        "method": "GET",
        "path": "/malformed-sse",
        "respond": {
            "kind": "stream",
            "framing": "raw",
            "headers": {"Content-Type": "text/event-stream"},
            "steps": [{"action": "chunk", "data": "data: {invalid json}\n\n"}],
        },
    })

    assert httpx.get(f"{mokksy.base_url}/malformed-sse").text == "data: {invalid json}\n\n"
# snips-end: failure_simulation_malformed


# [SRV-75]
# snips-start: failure_simulation_partial
def test_partial_failure(mokksy: MokksyClient) -> None:
    mokksy.register({
        "method": "GET",
        "path": "/partial-stream",
        "respond": {"kind": "stream", "framing": "raw", "steps": [{"action": "chunk", "data": "first\n"}, {"action": "abort", "delayMs": 50}]},
    })

    with pytest.raises(httpx.RemoteProtocolError):
        httpx.get(f"{mokksy.base_url}/partial-stream")
# snips-end: failure_simulation_partial


# [SRV-145, CLIENT-23]
def test_wrong_data() -> None:
    runpy.run_path(str(Path(__file__).with_name("wrong_data.py")))
