import os
import subprocess
import sys
from pathlib import Path

import httpx
import pytest

from mokksy import Mokksy, MokksyScope

SRC = str(Path(__file__).parent.parent / "src")


def get(mokksy: MokksyScope, path: str) -> httpx.Response:
    return httpx.get(f"{mokksy.base_url}{path}")


def test_verify_passes_on_exact_count(mokksy: MokksyScope) -> None:
    # [CLIENT-34, PY-31]
    stub = mokksy.get("/v").reply_text("x")
    get(mokksy, "/v")
    stub.verify(1)
    stub.verify(times=1)


def test_verify_mismatch_lists_expected_actual_and_near_misses(mokksy: MokksyScope) -> None:
    # [CLIENT-34, PY-31, PY-1]
    stub = mokksy.get("/v").header("x-a", "1").reply_text("x")
    get(mokksy, "/v")
    with pytest.raises(AssertionError) as e:
        stub.verify(2)
    message = str(e.value)
    assert "served 0 request(s), expected 2" in message
    assert "GET /v" in message
    assert "x-a" in message


def test_verify_without_near_misses(mokksy: MokksyScope) -> None:
    # [CLIENT-34]
    stub = mokksy.get("/quiet").reply_text("x")
    with pytest.raises(AssertionError, match="no unmatched request came close"):
        stub.verify(1)


@pytest.mark.parametrize(("times", "error"), [(True, TypeError), (1.0, TypeError), ("1", TypeError), (-1, ValueError)])
def test_verify_validates_times(mokksy: MokksyScope, times: object, error: type[Exception]) -> None:
    # [PY-31]
    stub = mokksy.get("/t").reply_text("x")
    with pytest.raises(error):
        stub.verify(times)  # pyright: ignore[reportArgumentType]


def test_verify_mismatch_survives_python_O(mokksy_server: Mokksy) -> None:
    # [PY-31]
    code = (
        "import os\n"
        "from mokksy import Mokksy\n"
        "with Mokksy.connect(os.environ['MOKKSY_URL']).scope() as s:\n"
        "    stub = s.get('/o').reply_text('x')\n"
        "    try:\n"
        "        stub.verify(1)\n"
        "    except AssertionError:\n"
        "        print('raised')\n"
    )
    out = subprocess.run(
        [sys.executable, "-O", "-c", code],
        check=False,
        capture_output=True,
        text=True,
        env={**os.environ, "PYTHONPATH": SRC, "MOKKSY_URL": mokksy_server.base_url},
        timeout=30,
    )
    assert out.stdout.strip() == "raised", out.stderr


def test_counts_and_requests_cover_only_that_stub(mokksy: MokksyScope) -> None:
    # [CLIENT-31]
    a = mokksy.get("/a").reply_text("a")
    b = mokksy.get("/b").reply_text("b")
    get(mokksy, "/a")
    get(mokksy, "/a")
    get(mokksy, "/b")
    assert (a.match_count(), b.match_count()) == (2, 1)
    assert [r.path for r in b.requests()] == ["/b"]
    assert len(mokksy.requests()) == 3
    assert len(mokksy.requests(a.id)) == 2


def test_journal_entry_fields(mokksy: MokksyScope) -> None:
    # [CLIENT-35, PY-30]
    stub = mokksy.post("/j").reply_text("x")
    httpx.post(f"{mokksy.base_url}/j?q=1", json={"a": {"b": [1]}}, headers={"x-h": "v"})
    (entry,) = mokksy.requests()
    assert (entry.method, entry.path, entry.query, entry.matched_stub) == ("POST", "/j", "q=1", stub.id)
    assert entry.scope is not None
    assert entry.headers["x-h"] == "v"
    assert entry.timestamp_ms > 0
    assert entry.closest_stub is None
    assert entry.body("/a/b/0") == 1


def test_unmatched_request_has_closest_stub(mokksy: MokksyScope) -> None:
    # [CLIENT-35]
    stub = mokksy.get("/c").header("x-a", "1").reply_text("x")
    get(mokksy, "/c")
    (miss,) = mokksy.unmatched_requests(stub.id)
    assert miss.closest_stub is not None
    assert miss.closest_stub.id == stub.id
    assert miss.closest_stub.failed


def test_verify_no_unexpected_requests_lists_unmatched(mokksy: MokksyScope) -> None:
    # [CLIENT-40]
    mokksy.verify_no_unexpected_requests()
    get(mokksy, "/nobody-home")
    with pytest.raises(AssertionError, match="GET /nobody-home"):
        mokksy.verify_no_unexpected_requests()


def test_verify_no_unmatched_stubs_lists_stub(mokksy: MokksyScope) -> None:
    # [CLIENT-41]
    stub = mokksy.get("/idle").reply_text("x")
    with pytest.raises(AssertionError, match="/idle"):
        mokksy.verify_no_unmatched_stubs()
    get(mokksy, "/idle")
    mokksy.verify_no_unmatched_stubs()
    assert stub.match_count() == 1
