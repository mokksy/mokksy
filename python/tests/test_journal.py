import threading
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from typing import Any

import pytest

from mokksy import MokksyClient, RecordedRequest

BODY = {"a": [{"b": 1}], "arr": [1, 2], "k/e~y": "v", "": "empty-key"}


def request(body: Any = BODY, **extra: Any) -> RecordedRequest:
    wire: dict[str, Any] = {
        "seq": 1,
        "exchange": 1,
        "type": "request",
        "method": "POST",
        "path": "/p",
        "headers": {},
        "timestampMs": 1,
        "body": body,
    }
    wire.update(extra)
    return RecordedRequest.from_wire(wire)


def test_whole_body_for_missing_or_empty_pointer() -> None:
    # [PY-30, CLIENT-35]
    r = request()
    assert r.body() == BODY
    assert r.body("") == BODY


@pytest.mark.parametrize(
    ("pointer", "expected"),
    [("/a/0/b", 1), ("/arr/1", 2), ("/k~1e~0y", "v"), ("/", "empty-key"), ("/a/0", {"b": 1})],
)
def test_pointer_resolves(pointer: str, expected: object) -> None:
    # [PY-30, CLIENT-35]
    assert request().body(pointer) == expected


@pytest.mark.parametrize("pointer", ["/a~2", "/arr/01", "/arr/-", "/arr/2", "/missing", "/a/0/b/c", "/arr/x"])
def test_missing_or_invalid_pointer_is_none(pointer: str) -> None:
    # [PY-30, CLIENT-35]
    assert request().body(pointer) is None


def test_pointer_without_leading_slash_is_rejected() -> None:
    # [PY-30]
    with pytest.raises(ValueError):
        request().body("a")


def test_wire_fields_are_typed() -> None:
    # [PY-30, CLIENT-35]
    r = request(
        query="x=1",
        scope="s",
        matchedStub="m",
        closestStub={"id": "c", "name": None, "failed": ["header x"]},
    )
    assert (r.method, r.path, r.query, r.scope, r.matched_stub, r.timestamp_ms) == ("POST", "/p", "x=1", "s", "m", 1)
    assert r.closest_stub is not None
    assert (r.closest_stub.id, r.closest_stub.failed) == ("c", ["header x"])
    assert request().closest_stub is None


def test_dropped_unmatched_entries_fail_the_unexpected_requests_check() -> None:
    # [CLIENT-73, CLIENT-34]
    class Handler(BaseHTTPRequestHandler):
        def do_GET(self) -> None:
            self._answer(200, b"[]")

        def do_POST(self) -> None:
            self.rfile.read(int(self.headers["content-length"]))
            self._answer(201, b'{"id":"s"}')

        def _answer(self, status: int, body: bytes) -> None:
            self.send_response(status)
            self.send_header("x-mokksy-count", "0")
            self.send_header("Mokksy-Journal-Dropped-Unmatched", "3")
            self.send_header("content-length", str(len(body)))
            self.end_headers()
            self.wfile.write(body)

        def log_message(self, format: str, *args: object) -> None:
            pass

    server = ThreadingHTTPServer(("127.0.0.1", 0), Handler)
    threading.Thread(target=server.serve_forever, daemon=True).start()
    try:
        url = f"http://127.0.0.1:{server.server_port}"
        with (
            MokksyClient.connect(url) as client,
            pytest.raises(AssertionError, match="3 unmatched requests were dropped"),
        ):
            client.verify_no_unexpected_requests()
        with MokksyClient.connect(url) as client:
            stub = client.register({"path": "/p", "respond": {"kind": "raw"}})
            with pytest.raises(AssertionError, match="3 unmatched requests were dropped"):
                stub.verify(times=1)
    finally:
        server.shutdown()
        server.server_close()
