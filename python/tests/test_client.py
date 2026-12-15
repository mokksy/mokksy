import time
import uuid
from collections.abc import Callable
from pathlib import Path
from unittest.mock import Mock

import httpx
import pytest

from mokksy import MokksyClient, MokksyError, MokksyServer
from mokksy._server import _resolve_binary
from mokksy._stub import Stub

FakeAdmin = Callable[[dict[str, int]], str]
CLOSED_PORT_URL = "http://127.0.0.1:1"


def test_near_matcher_omits_only_default_epsilon() -> None:
    # [CLIENT-28, SRV-51]
    stub = Stub(Mock(), "POST", "/test")
    stub.match_near("/a", 1).match_near("/b", 1, 1e-6).match_near("/c", 1, 0)
    assert stub._match == [
        {"path": "/a", "near": 1},
        {"path": "/b", "near": 1},
        {"path": "/c", "near": 1, "epsilon": 0},
    ]


def test_connect_leaves_server_running_on_close(mokksy_server: MokksyClient) -> None:
    # [CLIENT-10, CLIENT-11]
    MokksyClient.connect(mokksy_server.base_url).close()
    assert httpx.get(f"{mokksy_server.base_url}/__mokksy/health").is_success


def test_connect_to_closed_port_fails_fast() -> None:
    # [CLIENT-10]
    started = time.monotonic()
    with pytest.raises(MokksyError, match="Cannot reach"):
        MokksyClient.connect(CLOSED_PORT_URL)
    assert time.monotonic() - started < 6


def test_connect_unhealthy_server_fails(fake_admin: FakeAdmin) -> None:
    # [CLIENT-10]
    with pytest.raises(MokksyError, match="503"):
        MokksyClient.connect(fake_admin({"/__mokksy/health": 503}))


@pytest.mark.parametrize("url", ["not a url", "localhost:8080", "ftp://host", "http://"])
def test_connect_rejects_non_http_urls_without_request(url: str) -> None:
    # [CLIENT-10, PY-44]
    with pytest.raises(ValueError):
        MokksyClient.connect(url)


def test_open_with_url_does_not_own(mokksy_server: MokksyClient) -> None:
    # [CLIENT-12, PY-25]
    MokksyClient.open(url=mokksy_server.base_url).close()
    assert httpx.get(f"{mokksy_server.base_url}/__mokksy/health").is_success


def test_open_uses_mokksy_url_env(monkeypatch: pytest.MonkeyPatch, mokksy_server: MokksyClient) -> None:
    # [CLIENT-12, PY-25]
    monkeypatch.setenv("MOKKSY_URL", mokksy_server.base_url)
    with MokksyClient.open() as client:
        assert client.base_url == mokksy_server.base_url


def test_explicit_url_beats_env(monkeypatch: pytest.MonkeyPatch, mokksy_server: MokksyClient) -> None:
    # [CLIENT-12, PY-25]
    monkeypatch.setenv("MOKKSY_URL", CLOSED_PORT_URL)
    with MokksyClient.open(url=mokksy_server.base_url) as client:
        assert client.base_url == mokksy_server.base_url


def test_unreachable_env_url_is_a_setup_error(monkeypatch: pytest.MonkeyPatch) -> None:
    # [CLIENT-12, PY-25]
    monkeypatch.setenv("MOKKSY_URL", CLOSED_PORT_URL)
    with pytest.raises(MokksyError):
        MokksyClient.open()


def test_explicit_empty_url_is_a_setup_error(monkeypatch: pytest.MonkeyPatch, mokksy_server: MokksyClient) -> None:
    # [CLIENT-12, PY-25]
    monkeypatch.setenv("MOKKSY_URL", mokksy_server.base_url)
    with pytest.raises(ValueError):
        MokksyClient.open(url="")


def test_empty_env_url_counts_as_unset(monkeypatch: pytest.MonkeyPatch) -> None:
    # [CLIENT-12, PY-25]
    monkeypatch.setenv("MOKKSY_URL", "")
    with MokksyClient.open() as client:
        assert isinstance(client, MokksyServer)


def test_open_launches_with_explicit_binary_and_owns_it(monkeypatch: pytest.MonkeyPatch) -> None:
    # [CLIENT-12, PY-24, PY-25]
    good = _resolve_binary(None)
    monkeypatch.setenv("MOKKSY_BIN", "/no/such/mokksy")
    monkeypatch.delenv("MOKKSY_URL", raising=False)
    with MokksyClient.open(binary=Path(good)) as client:
        url = client.base_url
        assert isinstance(client, MokksyServer)
    with pytest.raises(httpx.TransportError):
        httpx.get(f"{url}/__mokksy/health", timeout=1)


def test_scopes_isolate_identical_stubs(mokksy_server: MokksyClient) -> None:
    # [CLIENT-50, CLIENT-51, PY-24]
    with mokksy_server.scope() as a, mokksy_server.scope() as b:
        assert "/__scope/" in a.base_url
        assert a.base_url != b.base_url
        sa = a.stub("GET", "/x").reply_text("from a")
        b.stub("GET", "/x").reply_text("from b")
        assert httpx.get(f"{a.base_url}/x").text == "from a"
        assert httpx.get(f"{b.base_url}/x").text == "from b"
        assert [r.matched_stub for r in a.requests()] == [sa.id]
        assert len(b.requests()) == 1
        a.close()
        a.close()
        assert httpx.get(f"{a.base_url}/x").status_code == 404
        assert httpx.get(f"{b.base_url}/x").text == "from b"
    assert httpx.get(f"{mokksy_server.base_url}/__mokksy/health").is_success


def test_register_mapping_returns_id(mokksy: MokksyClient) -> None:
    # [CLIENT-22]
    name = f"n-{uuid.uuid4()}"
    stub = mokksy.register({"method": "GET", "path": "/r", "name": name, "respond": {"kind": "raw", "body": "hi"}})
    assert stub.id
    assert stub.name == name
    assert httpx.get(f"{mokksy.base_url}/r").text == "hi"


def test_register_malformed_text_is_rejected_with_server_message(mokksy: MokksyClient) -> None:
    # [CLIENT-22, PY-41]
    with pytest.raises(MokksyError, match="Stub rejected: 400"):
        mokksy.register("{")


def test_register_unknown_kind_is_rejected(mokksy: MokksyClient) -> None:
    # [CLIENT-22]
    with pytest.raises(MokksyError, match="kind"):
        mokksy.register({"path": "/k", "respond": {"kind": "no-such-kind"}})


def test_remove_stub_true_then_false(mokksy: MokksyClient) -> None:
    # [CLIENT-30, CLIENT-32]
    stub = mokksy.stub("GET", "/gone").reply_text("x")
    assert mokksy.remove_stub(stub.id) is True
    assert mokksy.remove_stub(stub.id) is False
    removed = stub.remove()
    assert removed is False


def test_remove_stub_with_reserved_characters_in_id(mokksy: MokksyClient) -> None:
    # [CLIENT-33]
    stub_id = f"a/b ü?#{uuid.uuid4()}"
    mokksy.register({"id": stub_id, "path": "/odd", "respond": {"kind": "raw", "body": "x"}})
    assert mokksy.remove_stub(stub_id) is True


def test_reset_clears_stubs_and_requests(mokksy: MokksyClient) -> None:
    # [CLIENT-42]
    mokksy.stub("GET", "/z").reply_text("z")
    httpx.get(f"{mokksy.base_url}/z")
    mokksy.reset()
    assert mokksy.requests() == []
    assert httpx.get(f"{mokksy.base_url}/z").status_code == 404


def test_reset_failure_is_a_mokksy_error(fake_admin: FakeAdmin) -> None:
    # [CLIENT-42, PY-1]
    with MokksyClient.connect(fake_admin({"/__mokksy/reset": 400})) as client:
        with pytest.raises(MokksyError, match="400"):
            client.reset()
        client._closed = True  # pyright: ignore[reportPrivateUsage]  # a failing reset must not fail teardown


def test_transport_failure_is_a_mokksy_error() -> None:
    # [CLIENT-42, PY-1]
    with MokksyClient(CLOSED_PORT_URL) as client:
        with pytest.raises(MokksyError, match="POST /__mokksy/reset failed"):
            client.reset()
        with pytest.raises(MokksyError, match="POST /__mokksy/stubs failed"):
            client.register({"path": "/x", "respond": {"kind": "raw", "body": "x"}})


def _failing_stop() -> None:
    raise RuntimeError("stop failed")


def _raise_key_error(message: str):  # unannotated: a visible raise makes CodeQL flag the code after pytest.raises
    raise KeyError(message)


def test_body_exception_wins_over_close_failure() -> None:
    # [PY-24]
    with pytest.raises(KeyError) as e, MokksyClient(CLOSED_PORT_URL, stop=_failing_stop):
        _raise_key_error("body")
    assert any("stop failed" in note for note in e.value.__notes__)


def test_close_failure_propagates_when_body_succeeds_and_http_is_closed() -> None:
    # [PY-24]
    client = MokksyClient(CLOSED_PORT_URL, stop=_failing_stop)
    with pytest.raises(RuntimeError, match="stop failed"):
        client.close()
    assert client._http.is_closed  # pyright: ignore[reportPrivateUsage]
