"""pytest fixtures for Mokksy: `mokksy_server` (one server per session/xdist worker) and `mokksy` (one scope per test).

Both are opt-in: nothing starts unless a test requests them. The plugin is auto-registered as `mokksy.pytest_plugin`;
disable it with `-p no:mokksy.pytest_plugin`.

```python
import httpx


def test_inventory(mokksy: MokksyScope) -> None:
    mokksy.get("/inventory").reply_json({"available": 3})
    httpx.get(f"{mokksy.base_url}/inventory")
```
"""

import contextlib
from collections.abc import Generator, Iterator

import pytest

from mokksy import Mokksy, MokksyScope

_PASSED = pytest.StashKey[bool]()


class _TestFailed(Exception):
    """Makes the scope log an unfinished stub instead of raising over the test's own failure."""


@pytest.hookimpl(wrapper=True)
def pytest_runtest_makereport(
    item: pytest.Item, call: pytest.CallInfo[None]
) -> Generator[None, pytest.TestReport, pytest.TestReport]:
    report = yield
    if report.when in ("setup", "call"):  # setup resets it: a rerun must not inherit the earlier pass
        item.stash[_PASSED] = report.when == "call" and report.passed
    return report


@pytest.fixture(scope="session")
def mokksy_server() -> Iterator[Mokksy]:
    """The session's server per `Mokksy.open()` (`MOKKSY_URL`, else a local launch); only a launched one is stopped."""
    with Mokksy.open() as server:
        yield server


@pytest.fixture
def mokksy(mokksy_server: Mokksy, request: pytest.FixtureRequest) -> Iterator[MokksyScope]:
    """A private scope of the session server, reset at teardown even when the test fails.

    An unfinished stub fails a test that otherwise passed; after a failure it is only logged.
    """
    with contextlib.suppress(_TestFailed), mokksy_server.scope() as scope:
        yield scope
        if not request.node.stash.get(_PASSED, False):  # pyright: ignore[reportUnknownMemberType]
            raise _TestFailed
