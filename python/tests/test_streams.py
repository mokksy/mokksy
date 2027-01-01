import threading
import time
import uuid
from collections.abc import Callable, Generator
from contextlib import contextmanager
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

import httpx
import pytest

from mokksy import (
    Framing,
    LiveSse,
    LiveStream,
    LiveStub,
    Mokksy,
    MokksyError,
    MokksyScope,
    SseScript,
    StreamScript,
)


def unique_path() -> str:
    return f"/stream-{uuid.uuid4()}"


class Consumer:
    """Reads a streamed POST response in a thread: raw text chunks, the end state and any transport error."""

    def __init__(self, url: str) -> None:
        self.chunks: list[str] = []
        self.error: Exception | None = None
        self.thread = threading.Thread(target=self._run, args=(url,), daemon=True)
        self.thread.start()

    def _run(self, url: str) -> None:
        try:
            with httpx.stream("POST", url, json={}, timeout=5) as r:
                for text in r.iter_text():
                    self.chunks.append(text)
        except httpx.HTTPError as e:
            self.error = e

    def finish(self) -> str:
        self.thread.join(5)
        assert not self.thread.is_alive()
        return "".join(self.chunks)


def consume(mokksy: MokksyScope, path: str) -> Consumer:
    return Consumer(f"{mokksy.base_url}{path}")


def test_script_sse_plays_in_order_with_delay_and_error_frame(mokksy: MokksyScope) -> None:
    # [PY-50, CLIENT-60]
    path = unique_path()
    script = SseScript().send("a").send({"x": 1}, delay=0.15, event="m").error("boom")
    mokksy.sse(path).reply_script(script)
    started = time.monotonic()
    c = consume(mokksy, path)
    assert c.finish() == 'data: a\n\nevent: m\ndata: {"x":1}\n\nevent: error\ndata: boom\n\n'
    assert c.error is None
    assert time.monotonic() - started >= 0.15


def test_script_ndjson_framing(mokksy: MokksyScope) -> None:
    # [PY-50, CLIENT-60]
    path = unique_path()
    mokksy.stream(path).framing(Framing.NDJSON).reply_script(StreamScript().send({"n": 1}).send({"n": 2}))
    assert consume(mokksy, path).finish() == '{"n":1}\n{"n":2}\n'


def test_script_raw_framing(mokksy: MokksyScope) -> None:
    # [PY-50, CLIENT-60]
    path = unique_path()
    mokksy.stream(path).framing(Framing.RAW).reply_script(StreamScript().send("ab").send("cd"))
    assert consume(mokksy, path).finish() == "abcd"


def test_script_abort_drops_connection(mokksy: MokksyScope) -> None:
    # [PY-50, CLIENT-60]
    path = unique_path()
    mokksy.stream(path).reply_script(StreamScript().send("a").abort(delay=0.05))
    c = consume(mokksy, path)
    c.finish()
    assert isinstance(c.error, httpx.RemoteProtocolError | httpx.ReadError)


def test_script_rejects_bad_delay_and_framing_without_request(mokksy_server: Mokksy) -> None:
    # [PY-43]
    with pytest.raises(ValueError):
        StreamScript().send("a", delay=-1)
    with pytest.raises(TypeError):
        StreamScript().abort(delay="1")  # pyright: ignore[reportArgumentType]
    with pytest.raises(ValueError):
        mokksy_server.stream(unique_path()).framing("xml")  # pyright: ignore[reportArgumentType]


def test_stream_stub_is_a_stub(mokksy: MokksyScope) -> None:
    # [PY-50]
    path = unique_path()
    mokksy.stream(path).header("x-k", "v").reply_error(418, message="teapot")
    assert httpx.post(f"{mokksy.base_url}{path}", headers={"x-k": "v"}).status_code == 418


def open_live(mokksy: MokksyScope) -> tuple[Consumer, LiveSse]:
    path = unique_path()
    stub = mokksy.sse(path).reply_live()
    c = consume(mokksy, path)
    return c, stub.await_connection(5)


def open_ndjson(mokksy: MokksyScope) -> tuple[Consumer, LiveStream]:
    path = unique_path()
    stub = mokksy.stream(path).framing(Framing.NDJSON).reply_live()
    c = consume(mokksy, path)
    return c, stub.await_connection(5)


def test_live_chunk_error_close(mokksy: MokksyScope) -> None:
    # [PY-50, CLIENT-61, CLIENT-63]
    c, live = open_live(mokksy)
    live.send("hi").send({"n": 1}, event="m").error("bad")
    live.close()
    assert c.finish() == 'data: hi\n\nevent: m\ndata: {"n":1}\n\nevent: error\ndata: bad\n\n'
    assert c.error is None


def test_live_ndjson(mokksy: MokksyScope) -> None:
    # [CLIENT-61]
    c, live = open_ndjson(mokksy)
    live.send({"n": 1})
    live.close()
    assert c.finish() == '{"n":1}\n'


def test_none_is_sent_as_json_null_by_scripts_and_live_streams(mokksy: MokksyScope) -> None:
    # [CLIENT-60, CLIENT-61]
    path = unique_path()
    mokksy.stream(path).framing(Framing.NDJSON).reply_script(StreamScript().send(None))
    assert consume(mokksy, path).finish() == "null\n"
    c, live = open_ndjson(mokksy)
    live.send(None)
    live.close()
    assert c.finish() == "null\n"


def test_live_abort_drops_connection(mokksy: MokksyScope) -> None:
    # [CLIENT-63]
    c, live = open_live(mokksy)
    live.abort()
    c.finish()
    assert isinstance(c.error, httpx.RemoteProtocolError | httpx.ReadError)


def test_command_after_close_is_rejected(mokksy: MokksyScope) -> None:
    # [CLIENT-63, SRV-113]
    c, live = open_live(mokksy)
    live.close()
    c.finish()
    with pytest.raises(MokksyError, match="404"):
        live.send("late")


def test_command_for_unknown_stream_is_rejected(mokksy: MokksyScope) -> None:
    # [CLIENT-63]
    with pytest.raises(MokksyError, match="404"):
        LiveStream(mokksy, "no-such-id").close()


def test_stream_id_is_percent_encoded_in_the_command_path() -> None:
    # [CLIENT-63]
    paths: list[str] = []

    class Handler(BaseHTTPRequestHandler):
        def do_GET(self) -> None:
            self.send_response(200)
            self.send_header("content-length", "0")
            self.end_headers()

        def do_POST(self) -> None:
            paths.append(self.path)
            self.send_response(204)
            self.end_headers()

        def log_message(self, format: str, *args: object) -> None:
            pass

    server = ThreadingHTTPServer(("127.0.0.1", 0), Handler)
    threading.Thread(target=server.serve_forever, daemon=True).start()
    try:
        with Mokksy.connect(f"http://127.0.0.1:{server.server_port}") as client:
            LiveStream(client, "no/such id?x").close()
    finally:
        server.shutdown()
        server.server_close()
    assert paths == ["/__mokksy/streams/no%2Fsuch%20id%3Fx/commands"]


def never_opened(client: MokksyScope) -> LiveStub[LiveSse]:
    """A live stub that was never registered, for waits against a server that cannot register one."""
    return LiveStub(client, "s1", None, LiveSse)


def test_await_times_out_when_nothing_opens(mokksy: MokksyScope) -> None:
    # [CLIENT-62]
    stub = mokksy.sse(unique_path()).reply_live()
    started = time.monotonic()
    with pytest.raises(MokksyError, match=f"No connection of stub {stub.id} opened"):
        stub.await_connection(0.2)
    assert time.monotonic() - started < 1


def test_await_rejects_bad_timeout_without_request() -> None:
    # [PY-43]
    stub = never_opened(MokksyScope("http://127.0.0.1:1"))  # a request would raise MokksyError, not the expected error
    with pytest.raises(ValueError):
        stub.await_connection(-1)
    with pytest.raises(TypeError):
        stub.await_connection("1")  # pyright: ignore[reportArgumentType]


def test_await_zero_timeout_never_polls() -> None:
    # [CLIENT-62]
    with pytest.raises(MokksyError, match="No connection of stub s1 opened"):
        never_opened(MokksyScope("http://127.0.0.1:1")).await_connection(0)


@contextmanager
def stalled_admin(send_headers: bool) -> Generator[str]:
    release = threading.Event()

    class Handler(BaseHTTPRequestHandler):
        def do_GET(self) -> None:
            if self.path.startswith("/__mokksy/streams"):
                if send_headers:
                    self.send_response(200)
                    self.send_header("content-length", "100")
                    self.end_headers()
                    self.wfile.flush()
                release.wait(10)
                return
            self.send_response(200)
            self.send_header("content-length", "0")
            self.end_headers()

        def log_message(self, format: str, *args: object) -> None:
            pass

    server = ThreadingHTTPServer(("127.0.0.1", 0), Handler)
    threading.Thread(target=server.serve_forever, daemon=True).start()
    try:
        yield f"http://127.0.0.1:{server.server_port}"
    finally:
        release.set()
        server.shutdown()
        server.server_close()


@pytest.mark.parametrize("send_headers", [False, True])
def test_await_deadline_holds_when_admin_response_stalls(send_headers: bool) -> None:
    # [CLIENT-62, PY-50]
    with stalled_admin(send_headers) as url, Mokksy.connect(url) as client:
        started = time.monotonic()
        with pytest.raises(MokksyError, match="No connection of stub s1 opened"):
            never_opened(client).await_connection(0.2)
        assert time.monotonic() - started < 1


@pytest.mark.parametrize("timeout", [1, 1e300])  # 1e300 must not overflow the wait
def test_admin_error_is_not_reported_as_timeout(fake_admin: Callable[[dict[str, int]], str], timeout: float) -> None:
    # [CLIENT-62]
    with (
        Mokksy.connect(fake_admin({"/__mokksy/streams": 500})) as client,
        pytest.raises(MokksyError, match="500"),
    ):
        never_opened(client).await_connection(timeout)


def test_unreachable_admin_is_not_reported_as_timeout() -> None:
    # [CLIENT-62]
    with pytest.raises(MokksyError) as e:
        never_opened(MokksyScope("http://127.0.0.1:1")).await_connection(1)
    assert "No connection of stub" not in str(e.value)


def test_scopes_await_their_own_stream_on_the_same_path(mokksy_server: Mokksy) -> None:
    # [CLIENT-50, PY-50]
    path = unique_path()
    with mokksy_server.scope() as a, mokksy_server.scope() as b:
        sa, sb = a.sse(path).reply_live(), b.sse(path).reply_live()
        ca, cb = consume(a, path), consume(b, path)
        la, lb = sa.await_connection(5), sb.await_connection(5)
        assert la.id != lb.id
        la.send("A").close()
        lb.send("B").close()
        assert ca.finish() == "data: A\n\n"
        assert cb.finish() == "data: B\n\n"


def test_scope_close_ends_live_streams(mokksy_server: Mokksy) -> None:
    # [SRV-115, PY-50]
    path = unique_path()
    with mokksy_server.scope() as scope:
        stub = scope.sse(path).reply_live()
        c = consume(scope, path)
        stub.await_connection(5)
    c.finish()
    assert c.error is None


def test_each_stub_finds_its_own_connections_one_by_one(mokksy: MokksyScope) -> None:
    # [CLIENT-126]
    path = unique_path()
    first = mokksy.sse(path).header("x-n", "1").reply_live()
    second = mokksy.sse(path).header("x-n", "2").reply_live()
    with httpx.Client(timeout=5) as http:

        def open(n: str) -> httpx.Response:
            return http.send(http.build_request("GET", mokksy.base_url + path, headers={"x-n": n}), stream=True)

        two, one, again = open("2"), open("1"), open("1")
        a, b = first.await_connection(5), first.await_connection(5)
        assert a.id != b.id
        a.send("a").close()
        b.send("b").close()
        second.await_connection(5).send("c").close()
        assert two.read() == b"data: c\n\n"
        assert sorted([one.read(), again.read()]) == [b"data: a\n\n", b"data: b\n\n"]
    with pytest.raises(MokksyError, match=first.id):
        first.await_connection(0.1)


def test_a_live_sse_connection_writes_every_field_comment_and_raw_bytes(mokksy: MokksyScope) -> None:
    # [CLIENT-63, CLIENT-125, CLIENT-126]
    c, live = open_live(mokksy)

    def greet(stream: LiveStream) -> None:  # a helper for any stream takes the SSE one
        stream.send("hi")

    greet(live)
    live.send("b", event="e", id="1", retry=0).comment("still here").send_raw(b"x").error("bad", id="2").close()
    assert (
        c.finish()
        == "data: hi\n\nevent: e\nid: 1\nretry: 0\ndata: b\n\n: still here\nxevent: error\nid: 2\ndata: bad\n\n"
    )
