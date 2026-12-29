import contextlib
import json
import threading
import time
import uuid
from collections.abc import Generator
from contextlib import contextmanager
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from typing import Any

import httpx
import pytest

from mokksy import (
    Event,
    EventQuery,
    JsonValue,
    MokksyClient,
    RequestEvent,
    ResponseEvent,
    StreamScript,
)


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

    everything = [e for e in mokksy.events(EventQuery.any()) if isinstance(e, RequestEvent)]
    first, second, third = (e.seq for e in everything)
    assert [e.request.path for e in everything] == [pay, pay, ship]

    def seqs(query: EventQuery[Any]) -> list[int]:
        return [e.seq for e in mokksy.events(query)]

    assert seqs(EventQuery.request(pay).match_equals("/amount", 20)) == [second]
    assert seqs(EventQuery.any().match_contains("/note", "first")) == [first]
    assert seqs(EventQuery.any().match_near("/amount", 10)) == [first]
    assert [e.type for e in mokksy.events(EventQuery.any().stub(stub))] == ["request", "response"] * 2
    after = seqs(EventQuery.any().after(everything[1]))
    assert third in after
    assert all(seq > second for seq in after)
    assert seqs(EventQuery.any().where(lambda e: e.body("/amount") == 20)) == [second]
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


def test_typed_queries_return_the_events_of_an_exchange(mokksy: MokksyClient, paths: tuple[str, str]) -> None:
    # [CLIENT-88, CLIENT-89, CLIENT-90, CLIENT-92]
    pay, _ = paths
    reply: dict[str, JsonValue] = {
        "kind": "raw",
        "status": 202,
        "body": '{"ok":true}',
        "contentType": "application/json",
    }
    mokksy.register({"path": pay, "recordResponse": True, "respond": reply})
    post(mokksy, pay, {"amount": 10})

    request = mokksy.await_event(EventQuery.request(pay))
    response = mokksy.await_event(EventQuery.response().exchange(request).status(202))

    assert response.status == 202
    assert response.body("/ok") is True
    assert response.exchange == request.seq
    assert response.request is None
    assert [type(e) for e in mokksy.events(EventQuery.any().exchange(request))] == [RequestEvent, ResponseEvent]


def test_a_webhook_reply_keeps_the_webhook_as_its_request(mokksy: MokksyClient, paths: tuple[str, str]) -> None:
    # [CLIENT-88, CLIENT-89]
    pay, ship = paths
    then: list[JsonValue] = [{"action": "webhook", "url": mokksy.base_url + ship}]
    mokksy.register({"path": pay, "respond": {"kind": "raw"}, "then": then})
    post(mokksy, pay, {})

    reply = mokksy.await_event(EventQuery.webhook_reply())

    assert reply.request.path == reply.path
    assert reply.path.endswith(ship)


@pytest.mark.parametrize("dropped", ["notRecorded", "tooLarge"])
def test_an_event_of_an_unknown_type_is_a_plain_event(dropped: str) -> None:
    # [CLIENT-89]
    wire: dict[str, object] = {
        "seq": 2, "exchange": 1, "type": "later", "method": "GET", "path": "/p", "headers": {},
        "timestampMs": 1, "body": None, "stream": "s-1", "status": 7, "bodyDropped": dropped,
    }  # fmt: skip

    event = Event.from_wire(wire)

    assert type(event) is Event
    assert (event.stream, event.status, event.body_dropped, event.request) == ("s-1", 7, dropped, None)


def test_a_streamed_reply_has_chunks_and_an_end(mokksy: MokksyClient, paths: tuple[str, str]) -> None:
    # [CLIENT-89, CLIENT-90, CLIENT-92]
    pay, _ = paths
    mokksy.stream(pay).record_response(True).reply_script(StreamScript().chunk("a").abort(delay=0.01))
    with contextlib.suppress(httpx.HTTPError):
        post(mokksy, pay, {})

    close = mokksy.await_event(EventQuery.connection_closed().path(pay))
    assert close.stream is not None
    chunk = mokksy.await_event(EventQuery.stream_chunk().stream(close.stream))

    assert close.aborted
    assert close.handshake is None
    assert chunk.body() == "a"
    assert chunk.handshake is None


def test_await_order_waits_for_each_query_in_turn(mokksy: MokksyClient, paths: tuple[str, str]) -> None:
    # [CLIENT-91]
    pay, ship = paths
    mokksy.register({"path": pay, "respond": {"kind": "raw"}})

    def send() -> None:
        post(mokksy, pay, {})
        post(mokksy, ship, {})

    later = threading.Timer(0.1, send)
    later.start()
    events = mokksy.await_order(EventQuery.request(pay), EventQuery.response().path(pay), EventQuery.request(ship))
    later.join()

    assert [(e.type, e.path) for e in events] == [("request", pay), ("response", pay), ("request", ship)]
    with pytest.raises(AssertionError, match=f"No event request {pay} after #"):
        mokksy.await_order(EventQuery.request(ship), EventQuery.request(pay), timeout=0.1)


def test_the_queries_of_an_order_share_one_timeout() -> None:
    # [CLIENT-91]
    event: dict[str, object] = {"seq": 9, "exchange": 9, "type": "request", "method": "POST", "path": "/p", "headers": {},
             "timestampMs": 1, "body": None}  # fmt: skip

    class Slow(BaseHTTPRequestHandler):
        def do_GET(self) -> None:
            self.reply({"status": "ok"})

        def do_POST(self) -> None:
            self.rfile.read(int(self.headers["content-length"]))
            time.sleep(0.7)
            self.reply([event])

        def reply(self, value: object) -> None:
            body = json.dumps(value).encode()
            self.send_response(200)
            self.send_header("mokksy-journal-last-seq", "9")
            self.send_header("content-length", str(len(body)))
            self.end_headers()
            with contextlib.suppress(OSError):
                self.wfile.write(body)

        def log_message(self, format: str, *args: object) -> None:
            pass

    server = ThreadingHTTPServer(("127.0.0.1", 0), Slow)
    threading.Thread(target=server.serve_forever, daemon=True).start()
    try:
        with MokksyClient(f"http://127.0.0.1:{server.server_port}") as client, pytest.raises(AssertionError):
            client.await_order(EventQuery.any(), EventQuery.any(), timeout=0.1)
    finally:
        server.shutdown()
        server.server_close()


def test_an_order_not_found_after_a_drop_is_unknown() -> None:
    # [CLIENT-91]
    late = EventQuery.request("/late")
    with fake_server() as client, pytest.raises(AssertionError) as failure:
        client.await_order(late, late, timeout=0.5)
    assert "No event request /late after #9" in str(failure.value)
    assert "#4 were dropped" in str(failure.value)
    assert "result is unknown" in str(failure.value)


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
                "exchange": 1,
                "method": "POST",
                "path": "/late",
                "headers": {},
                "timestampMs": 1,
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
