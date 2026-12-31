from pathlib import Path

import httpx
import pytest

from mokksy import Mokksy
from mokksy._server import _resolve_binary

SRC = str(Path(__file__).resolve().parents[1] / "src")


@pytest.fixture(scope="session")
def binary() -> str:
    """Resolved before pytester changes the cwd, which the repo-relative lookup depends on."""
    return _resolve_binary(None)


@pytest.fixture
def inner(binary: str, pytester: pytest.Pytester, monkeypatch: pytest.MonkeyPatch) -> pytest.Pytester:
    """A pytester whose inner sessions load the plugin, import `mokksy` from src and start their own server."""
    monkeypatch.setenv("PYTHONPATH", SRC)
    monkeypatch.setenv("MOKKSY_BIN", binary)
    monkeypatch.delenv("MOKKSY_URL", raising=False)
    pytester.makeconftest('pytest_plugins = ["mokksy.pytest_plugin"]')
    return pytester


def test_spec_example_passes_verbatim(inner: pytest.Pytester) -> None:
    # [PY-60]
    inner.makepyfile(
        """
        import httpx

        from mokksy import MokksyScope


        def test_inventory(mokksy: MokksyScope) -> None:
            inventory = mokksy.get("/inventory").reply_json({"available": 3})

            with httpx.Client(base_url=mokksy.base_url) as client:
                response = client.get("/inventory")

            assert response.status_code == 200
            assert response.json() == {"available": 3}
            inventory.verify(times=1)
        """
    )
    inner.runpytest_subprocess(timeout=60).assert_outcomes(passed=1)


def test_scope_is_reset_even_when_test_fails(inner: pytest.Pytester) -> None:
    # [PY-60, CLIENT-51]
    inner.makepyfile(
        """
        import httpx

        scopes = []


        def test_a_fails(mokksy):
            scopes.append(mokksy)
            mokksy.get("/x").reply_json({})
            httpx.get(f"{mokksy.base_url}/x")
            assert len(mokksy.requests()) == 1
            raise RuntimeError("intended")


        def test_b_sees_a_scope_reset(mokksy_server):
            assert scopes[0].requests() == []
            assert scopes[0].stubs() == []
        """
    )
    result = inner.runpytest_subprocess(timeout=60)
    result.assert_outcomes(passed=1, failed=1)
    result.stdout.fnmatch_lines(["*RuntimeError: intended*"])


def test_nothing_starts_unless_requested(inner: pytest.Pytester) -> None:
    # [PY-60]
    inner.makeconftest(
        """
        from mokksy import Mokksy

        pytest_plugins = ["mokksy.pytest_plugin"]


        def fail(*args, **kwargs):
            raise RuntimeError("server started")


        Mokksy.start = fail
        """
    )
    inner.makepyfile(
        """
        def test_no_fixtures():
            pass


        def test_requests(mokksy_server):
            pass
        """
    )
    result = inner.runpytest_subprocess(timeout=60)
    result.assert_outcomes(passed=1, errors=1)
    result.stdout.fnmatch_lines(["*RuntimeError: server started*"])


def test_session_fixture_connects_to_mokksy_url_without_owning_it(
    inner: pytest.Pytester, mokksy_server: Mokksy, monkeypatch: pytest.MonkeyPatch
) -> None:
    # [PY-60, CLIENT-12]
    monkeypatch.setenv("MOKKSY_URL", mokksy_server.base_url)
    inner.makepyfile(
        f"""
        def test_connected(mokksy_server):
            assert mokksy_server.base_url == {mokksy_server.base_url!r}
        """
    )
    inner.runpytest_subprocess(timeout=60).assert_outcomes(passed=1)
    assert httpx.get(f"{mokksy_server.base_url}/__mokksy/health").is_success


def test_each_xdist_worker_has_its_own_server(inner: pytest.Pytester) -> None:
    # [PY-61]
    inner.makepyfile(
        """
        import os
        from pathlib import Path


        def record(mokksy_server, name):
            out = Path("urls")
            out.mkdir(exist_ok=True)
            (out / f"{os.environ['PYTEST_XDIST_WORKER']}-{name}").write_text(mokksy_server.base_url)


        def test_one(mokksy_server):
            record(mokksy_server, "one")


        def test_two(mokksy_server):
            record(mokksy_server, "two")
        """
    )
    inner.runpytest_subprocess("-n", "2", "--dist=each", timeout=60).assert_outcomes(passed=4)
    urls_by_worker: dict[str, set[str]] = {}
    for f in (inner.path / "urls").iterdir():
        urls_by_worker.setdefault(f.name.split("-")[0], set()).add(f.read_text())
    assert len(urls_by_worker) == 2
    assert all(len(urls) == 1 for urls in urls_by_worker.values())
    assert len({url for urls in urls_by_worker.values() for url in urls}) == 2


def test_a_failed_test_keeps_its_failure_over_an_unfinished_stub(inner: pytest.Pytester) -> None:
    # [CLIENT-111]
    inner.makepyfile(
        """
        def test_fails(mokksy):
            mokksy.get("/unfinished")
            assert False, "the real failure"

        def test_passes(mokksy):
            mokksy.get("/unfinished")
        """
    )
    result = inner.runpytest_subprocess(timeout=60)
    result.assert_outcomes(failed=1, passed=1, errors=1)  # the passing one errors at teardown
    result.stdout.fnmatch_lines(["*Unfinished stub*"])


def test_an_unfinished_stub_is_only_logged_when_setup_fails_or_the_test_skips(inner: pytest.Pytester) -> None:
    # [CLIENT-111]
    inner.makepyfile(
        """
        import pytest

        @pytest.fixture
        def broken(mokksy):
            mokksy.get("/unfinished")
            raise RuntimeError("setup")

        def test_setup_fails(broken):
            pass

        def test_skips(mokksy):
            mokksy.get("/unfinished")
            pytest.skip("later")
        """
    )
    result = inner.runpytest_subprocess(timeout=60)
    result.assert_outcomes(errors=1, skipped=1)
    result.stdout.no_fnmatch_line("*MokksyError*")


def test_a_rerun_whose_setup_fails_does_not_inherit_the_earlier_pass(inner: pytest.Pytester) -> None:
    # [CLIENT-111]
    inner.makeconftest(
        """
        from _pytest.runner import runtestprotocol

        pytest_plugins = ["mokksy.pytest_plugin"]

        def pytest_runtest_protocol(item, nextitem):
            for _ in range(2):  # as pytest-rerunfailures does
                runtestprotocol(item, nextitem=nextitem)
            return True
        """
    )
    inner.makepyfile(
        """
        import pytest

        runs = []

        @pytest.fixture
        def flaky(mokksy):
            if runs:
                mokksy.get("/unfinished")
                raise RuntimeError("setup")

        def test_reruns(flaky):
            runs.append(1)
        """
    )
    result = inner.runpytest_subprocess(timeout=60)
    result.assert_outcomes(passed=1, errors=1)
    result.stdout.no_fnmatch_line("*MokksyError*")
