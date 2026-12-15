import os
from collections.abc import Iterator

# The A2A SDK's deprecated legacy tracing is on whenever OpenTelemetry is installed; these tests don't trace.
os.environ.setdefault("OTEL_INSTRUMENTATION_A2A_SDK_ENABLED", "false")

import pytest

from mokksy import MokksyClient

pytest_plugins = ["mokksy.pytest_plugin"]


@pytest.fixture(autouse=True)
def no_unexpected_requests(mokksy: MokksyClient) -> Iterator[None]:
    """Fails a test whose SDK sent a request no stub matched; runs before the scope is reset."""
    yield
    mokksy.verify_no_unexpected_requests()
