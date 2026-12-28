import contextlib
import json
import threading
import time
import uuid
from collections.abc import Generator
from contextlib import contextmanager
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

import httpx
import pytest

from mokksy import EventQuery, JsonValue, MokksyClient


@pytest.fixture
def paths() -> tuple[str, str]:
    return f"/pay-{uuid.uuid4()}", f"/ship-{uuid.uuid4()}"


def post(mokksy: MokksyClient, path: str, body: object) -> None:
    httpx.post(mokksy.base_url + path, json=body)


def post_later(mokksy: MokksyClient, path: str, body: object) -> threading.Timer:
    timer = threading.Timer(0.1, post, (mokksy, path, body))
    timer.start()
    return timer


def test_events_are_filtered_by_path_stub_matchers_position_and_predicate(
    mokksy: MokksyClient, paths: tuple[str, str]
) -> None:
    # [CLIENT-80]
    pay, ship = paths
    stub = mokksy.register({"path": pay, "respond": {"kind": "raw"}})
    post(mokksy, pay, {"amount": 10, "note": "first order"})
    post(mokksy, pay, {"amount": 20})
    post(mokksy, ship, {})

    everything = mokksy.events(EventQuery.any())
    first, second, third = (e.seq for e in everything)
    assert [e.request.path for e in everything] == [pay, pay, ship]
    assert {e.type for e in everything} == {"request"}

    def seqs(query: EventQuery) -> list[int]:
        return [e.seq for e in mokksy.events(query)]

    assert seqs(EventQuery.request(pay).match_equals("/amount", 20)) == [second]
    assert seqs(EventQuery.any().match_contains("/note", "first")) == [first]
    assert seqs(EventQuery.any().match_near("/amount", 10)) == [first]
    assert seqs(EventQuery.any().stub(stub)) == [first, second]
    assert seqs(EventQuery.any().after(everything[1])) == [third]
    assert seqs(EventQuery.any().where(lambda e: e.request.body("/amount") == 20)) == [second]
    with pytest.raises(ValueError):
        EventQuery.any().match_equals("/amount", None)


def test_await_waits_for_later_arrivals_and_lists_what_came_on_timeout(
    mokksy: MokksyClient, paths: tuple[str, str]
) -> None:
    # [CLIENT-80]
    pay, ship = paths
    post(mokksy, pay, {"n": 1})
    later = post_later(mokksy, pay, {"n": 2})
    both = mokksy.await_events(EventQuery.request(pay), 2)
    assert [e.request.body("/n") for e in both] == [1, 2]
    later.join()
    assert mokksy.await_event(EventQuery.request(pay)) == both[0]

    with pytest.raises(AssertionError) as failure:
        mokksy.await_event(EventQuery.request(ship), 0.1)
    assert f"No event request {ship}" in str(failure.value)
    assert f"POST {pay}" in str(failure.value)
    with pytest.raises(AssertionError, match="Found 2 of 3 events"):
        mokksy.await_events(EventQuery.request(pay), 3, 0.1)
    with pytest.raises(ValueError):
        mokksy.await_events(EventQuery.request(pay), 0)
    with pytest.raises(ValueError):
        mokksy.await_event(EventQuery.request(pay), -1)


def test_counts_absence_and_order_are_verified(mokksy: MokksyClient, paths: tuple[str, str]) -> None:
    # [CLIENT-81]
    pay, ship = paths
    post(mokksy, pay, {})
    post(mokksy, ship, {})

    mokksy.verify_events(EventQuery.request(pay), 1)
    with pytest.raises(AssertionError, match="expected 2, found 1"):
        mokksy.verify_events(EventQuery.request(pay), 2)
    mokksy.verify_no_events(EventQuery.request(pay).where(lambda _: False), 0.1)
    with pytest.raises(AssertionError):
        mokksy.verify_no_events(EventQuery.request(pay), 0.1)
    mokksy.verify_order(EventQuery.request(pay), EventQuery.request(ship))
    with pytest.raises(AssertionError):
        mokksy.verify_order(EventQuery.request(ship), EventQuery.request(pay))


def test_await_requests_waits_for_the_stub_to_serve(mokksy: MokksyClient, paths: tuple[str, str]) -> None:
    # [CLIENT-82]
    pay, _ = paths
    stub = mokksy.register({"path": pay, "respond": {"kind": "raw"}})
    later = post_later(mokksy, pay, {})
    stub.await_requests(1)
    later.join()
    with pytest.raises(AssertionError, match=r"served 1 request\(s\), expected 2"):
        stub.await_requests(2, 0.1)


@contextmanager
def fake_server(stall: float = 0) -> Generator[MokksyClient]:
    """A server whose event queries report a drop and find the event on the third, after `stall` seconds."""
    queries: list[None] = []
    released = threading.Event()

    class Handler(BaseHTTPRequestHandler):
        def do_GET(self) -> None:
            if self.path.startswith("/__mokksy/unmatched"):
                released.wait(stall)
            self.reply({"status": "ok"} if self.path == "/__mokksy/health" else [])

        def do_POST(self) -> None:
            self.rfile.read(int(self.headers["content-length"]))
            if self.path == "/__mokksy/stubs":
                self.reply({"id": "s"}, 201)
                return
            released.wait(stall)
            queries.append(None)
            late: dict[str, object] = {
                "seq": 9,
                "type": "request",
                "method": "POST",
                "path": "/late",
                "headers": {},
                "receivedAtMs": 1,
                "body": None,
            }
            self.reply([late] if len(queries) == 3 else [])

        def reply(self, value: object, status: int = 200) -> None:
            body = json.dumps(value).encode()
            self.send_response(status)
            self.send_header("x-mokksy-count", "0")
            self.send_header("mokksy-journal-last-seq", "8")
            self.send_header("mokksy-journal-dropped-through", "4")
            self.send_header("content-length", str(len(body)))
            self.end_headers()
            self.wfile.write(body)

        def log_message(self, format: str, *args: object) -> None:
            pass

    server = ThreadingHTTPServer(("127.0.0.1", 0), Handler)
    threading.Thread(target=server.serve_forever, daemon=True).start()
    try:
        yield MokksyClient.connect(f"http://127.0.0.1:{server.server_port}")
    finally:
        released.set()
        server.shutdown()
        server.server_close()


def test_dropped_events_fail_counts_but_not_waiting() -> None:
    # [CLIENT-80, CLIENT-81]
    with fake_server() as mokksy:
        assert mokksy.await_event(EventQuery.any()).seq == 9
        with pytest.raises(AssertionError, match="#4 were dropped"):
            mokksy.verify_no_events(EventQuery.any(), 0.1)
        with pytest.raises(AssertionError, match="#4 were dropped"):
            mokksy.verify_events(EventQuery.any(), 0)


def test_a_stalled_server_fails_a_wait_instead_of_hanging_it() -> None:
    # [CLIENT-80, CLIENT-81]
    with fake_server(stall=30) as mokksy:
        started = time.monotonic()
        with pytest.raises(AssertionError):
            mokksy.await_event(EventQuery.any(), 0.1)
        with pytest.raises(AssertionError):
            mokksy.verify_no_events(EventQuery.any(), 0.1)
        assert time.monotonic() - started < 5


def test_a_stalled_near_miss_lookup_still_reports_the_count() -> None:
    # [CLIENT-82]
    with fake_server(stall=30) as mokksy:
        stub = mokksy.register({})
        with pytest.raises(AssertionError, match="expected 1; the unmatched requests could not be listed"):
            stub.await_requests(1, 0.1)


def test_a_slow_server_cannot_stretch_a_wait_past_a_second_after_its_timeout() -> None:
    # [CLIENT-80, CLIENT-81]
    class Slow(BaseHTTPRequestHandler):
        def do_GET(self) -> None:
            self.reply(b"{}")

        def do_POST(self) -> None:
            self.rfile.read(int(self.headers["content-length"]))
            time.sleep(0.6)
            self.reply(b"[]")

        def reply(self, body: bytes) -> None:
            self.send_response(200)
            self.send_header("mokksy-journal-last-seq", "0")
            self.send_header("content-length", str(len(body)))
            self.end_headers()
            self.wfile.write(body)

        def log_message(self, format: str, *args: object) -> None:
            pass

    server = ThreadingHTTPServer(("127.0.0.1", 0), Slow)
    threading.Thread(target=server.serve_forever, daemon=True).start()
    try:
        mokksy = MokksyClient.connect(f"http://127.0.0.1:{server.server_port}")
        for wait in (mokksy.await_event, mokksy.verify_no_events):
            started = time.monotonic()
            with pytest.raises(AssertionError):
                wait(EventQuery.any(), 0.05)
            assert time.monotonic() - started < 1.5
    finally:
        server.shutdown()
        server.server_close()


@contextmanager
def handled_by(handler: type[BaseHTTPRequestHandler]) -> Generator[MokksyClient]:
    server = ThreadingHTTPServer(("127.0.0.1", 0), handler)
    threading.Thread(target=server.serve_forever, daemon=True).start()
    try:
        yield MokksyClient.connect(f"http://127.0.0.1:{server.server_port}")
    finally:
        server.shutdown()
        server.server_close()


def test_a_trickling_body_cannot_stretch_a_wait_past_a_second_after_its_timeout() -> None:
    # [CLIENT-80]
    class Trickling(BaseHTTPRequestHandler):
        def do_GET(self) -> None:
            self.send_response(200)
            self.send_header("content-length", "0")
            self.end_headers()

        def do_POST(self) -> None:
            self.rfile.read(int(self.headers["content-length"]))
            self.send_response(200)
            self.send_header("mokksy-journal-last-seq", "0")
            self.end_headers()  # no length: the body ends when the connection does
            with contextlib.suppress(OSError):
                for part in ("[", *" " * 8, "]"):
                    self.wfile.write(part.encode())
                    time.sleep(0.3)

        def log_message(self, format: str, *args: object) -> None:
            pass

    with handled_by(Trickling) as mokksy:
        started = time.monotonic()
        with pytest.raises(AssertionError, match="did not answer in time"):
            mokksy.await_event(EventQuery.any(), 0.05)
        assert time.monotonic() - started < 1.5


def test_a_failed_lookup_for_the_message_does_not_replace_the_assertion() -> None:
    # [CLIENT-80, CLIENT-82]
    class Failing(BaseHTTPRequestHandler):
        queries = 0

        def do_GET(self) -> None:
            self.reply(500 if self.path.startswith("/__mokksy/unmatched") else 200, b"[]")

        def do_POST(self) -> None:
            self.rfile.read(int(self.headers["content-length"]))
            if self.path == "/__mokksy/stubs":
                self.reply(201, b'{"id": "s"}')
                return
            Failing.queries += 1
            self.reply(200 if Failing.queries == 1 else 500, b"[]")

        def reply(self, status: int, body: bytes) -> None:
            self.send_response(status)
            self.send_header("x-mokksy-count", "0")
            self.send_header("mokksy-journal-last-seq", "0")
            self.send_header("content-length", str(len(body)))
            self.end_headers()
            self.wfile.write(body)

        def log_message(self, format: str, *args: object) -> None:
            pass

    with handled_by(Failing) as mokksy:
        with pytest.raises(AssertionError, match="No event any event.*could not be listed"):
            mokksy.await_event(EventQuery.any(), 0)
        with pytest.raises(AssertionError, match="expected 1; the unmatched requests could not be listed"):
            mokksy.register({}).await_requests(1, 0)


def test_a_query_does_not_share_its_matcher_values() -> None:
    # [CLIENT-80]
    codes: list[JsonValue] = ["EUR"]
    query = EventQuery.any().match_equals("/codes", codes)
    saved = json.dumps(query.to_wire(0, 0))
    codes.append("USD")
    wire = query.to_wire(0, 0)
    assert json.dumps(wire) == saved
    match wire["match"]:
        case [{"equals": list(returned)}]:
            returned.append("GBP")
        case other:
            pytest.fail(f"unexpected matchers {other}")
    assert json.dumps(query.to_wire(0, 0)) == saved
