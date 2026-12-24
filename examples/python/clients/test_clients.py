import runpy
from collections.abc import Iterator
from pathlib import Path

import pytest
from mokksy import MokksyClient

HERE = Path(__file__).parent


# snips-start: clients_scope_python
@pytest.fixture(autouse=True)
def no_unexpected_requests(mokksy: MokksyClient) -> Iterator[None]:
    yield
    mokksy.verify_no_unexpected_requests()
# snips-end: clients_scope_python


# [CLIENT-22, CLIENT-23, CLIENT-60]
def test_stub_examples_run(mokksy: MokksyClient) -> None:
    runpy.run_path(str(HERE / "stubs.py"))["run"](mokksy)
