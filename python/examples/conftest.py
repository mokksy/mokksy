from collections.abc import Iterator

import pytest

from mokksy import MokksyClient

pytest_plugins = ["mokksy.pytest_plugin"]


@pytest.fixture(autouse=True)
def no_unexpected_requests(mokksy: MokksyClient) -> Iterator[None]:
    """Fails a test whose SDK sent a request no stub matched; runs before the scope is reset."""
    yield
    mokksy.verify_no_unexpected_requests()
