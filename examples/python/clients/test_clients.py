import runpy
from collections.abc import Iterator
from pathlib import Path

import httpx
import pytest
from mokksy import MokksyClient, MokksyServer

HERE = Path(__file__).parent


# snips-start: clients_scope_python
@pytest.fixture
def no_unexpected_requests(mokksy: MokksyClient) -> Iterator[None]:
    yield
    mokksy.verify_no_unexpected_requests()
# snips-end: clients_scope_python


# [CLIENT-40]
def test_first_test_runs() -> None:
    runpy.run_path(str(HERE / "first_test.py"))


# [CLIENT-12]
def test_remote_example_runs(monkeypatch: pytest.MonkeyPatch) -> None:
    # Its own server: the example registers a server-wide stub, which every scope of a shared server would see.
    connect = MokksyClient.connect
    with MokksyServer.start() as server:

        def fake_connect(_url: str) -> MokksyClient:
            return connect(server.base_url)

        monkeypatch.setattr(MokksyClient, "connect", fake_connect)
        runpy.run_path(str(HERE / "remote.py"))
        assert httpx.get(f"{server.base_url}/ping").text == "pong"
        server.verify_no_unexpected_requests()


# [CLIENT-22, CLIENT-23, CLIENT-60]
def test_stub_examples_run(mokksy: MokksyClient) -> None:
    runpy.run_path(str(HERE / "stubs.py"))["run"](mokksy)
    unexpected = [
        request for request in mokksy.unmatched_requests()
        if (request.method, request.path) != ("POST", "/live")  # The reader may poll before registration.
    ]
    assert not unexpected
