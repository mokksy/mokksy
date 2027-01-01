import runpy
from collections.abc import Iterator
from pathlib import Path

import pytest
from mokksy import MokksyScope, StreamScript
from websockets.sync.client import connect

HERE = Path(__file__).parent


# snips-start: clients_scope_python
@pytest.fixture(autouse=True)
def no_unexpected_requests(mokksy: MokksyScope) -> Iterator[None]:
    yield
    mokksy.verify_no_unexpected_requests()
# snips-end: clients_scope_python


# [CLIENT-22, CLIENT-23, CLIENT-60]
def test_stub_examples_run(mokksy: MokksyScope) -> None:
    runpy.run_path(str(HERE / "stubs.py"))["run"](mokksy)


# [CLIENT-84, CLIENT-85]
def test_mocks_a_web_socket(mokksy: MokksyScope) -> None:
    realtime = mokksy.web_socket("/realtime").on_open().reply(StreamScript())
    mokksy.web_socket("/realtime").on_message().reply(StreamScript().send("pong"))

    with connect(mokksy.base_url.replace("http", "ws", 1) + "/realtime") as socket:
        socket.send('"ping"')
        connection = realtime.await_connection(5)

        assert connection.await_message().body() == "ping"
        assert socket.recv(timeout=5) == "pong"
