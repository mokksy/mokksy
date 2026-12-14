"""pytest fixtures for Mokksy: `mokksy_server` (one server per session/xdist worker) and `mokksy` (one scope per test).

Both are opt-in: nothing starts unless a test requests them. The plugin is auto-registered as `mokksy.pytest_plugin`;
disable it with `-p no:mokksy.pytest_plugin`.

```python
import httpx


def test_inventory(mokksy: MokksyClient) -> None:
    mokksy.stub("GET", "/inventory").reply_json({"available": 3})
    httpx.get(f"{mokksy.base_url}/inventory")
```
"""

from collections.abc import Iterator

import pytest

from mokksy import MokksyClient


@pytest.fixture(scope="session")
def mokksy_server() -> Iterator[MokksyClient]:
    """The session's server per `MokksyClient.open()` (`MOKKSY_URL`, else a local launch); only a launched one is stopped."""
    with MokksyClient.open() as server:
        yield server


@pytest.fixture
def mokksy(mokksy_server: MokksyClient) -> Iterator[MokksyClient]:
    """A private scope of the session server, reset at teardown even when the test fails."""
    with mokksy_server.scope() as scope:
        yield scope
