import runpy
from collections.abc import Iterator
from pathlib import Path

import pytest
from mokksy import MokksyClient, MokksyServer

HERE = Path(__file__).parent


# snips-start: clients_scope_python
@pytest.fixture(autouse=True)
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


# [CLIENT-22, CLIENT-23, CLIENT-60]
def test_stub_examples_run() -> None:
    runpy.run_path(str(HERE / "stubs.py"))
