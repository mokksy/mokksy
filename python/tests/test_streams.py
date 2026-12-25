import threading
import time
import uuid
from collections.abc import Callable, Generator
from contextlib import contextmanager
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

import httpx
import pytest

from mokksy import Framing, LiveStream, MokksyClient, MokksyError, StreamScript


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


def consume(mokksy: MokksyClient, path: str) -> Consumer:
    return Consumer(f"{mokksy.base_url}{path}")


def test_script_sse_plays_in_order_with_delay_and_error_frame(mokksy: MokksyClient) -> None:
    # [PY-50, CLIENT-60]
    path = unique_path()
    script = StreamScript().chunk("a").chunk({"x": 1}, delay=0.15, event="m").error("boom")
    mokksy.stream(path).reply_script(script)
    started = time.monotonic()
    c = consume(mokksy, path)
    assert c.finish() == 'data: a\n\nevent: m\ndata: {"x":1}\n\nevent: error\ndata: boom\n\n'
    assert c.error is None
    assert time.monotonic() - started >= 0.15


def test_script_ndjson_framing(mokksy: MokksyClient) -> None:
    # [PY-50, CLIENT-60]
    path = unique_path()
    mokksy.stream(path).framing(Framing.NDJSON).reply_script(StreamScript().chunk({"n": 1}).chunk({"n": 2}))
    assert consume(mokksy, path).finish() == '{"n":1}\n{"n":2}\n'


def test_script_raw_framing(mokksy: MokksyClient) -> None:
    # [PY-50, CLIENT-60]
    path = unique_path()
    mokksy.stream(path).framing(Framing.RAW).reply_script(StreamScript().chunk("ab").chunk("cd"))
    assert consume(mokksy, path).finish() == "abcd"


def test_script_abort_drops_connection_and_skips_later_steps(mokksy: MokksyClient) -> None:
    # [PY-50, CLIENT-60]
    path = unique_path()
    mokksy.stream(path).reply_script(StreamScript().chunk("a").abort(delay=0.05).chunk("never"))
    c = consume(mokksy, path)
    text = c.finish()
    assert isinstance(c.error, httpx.RemoteProtocolError | httpx.ReadError)
    assert "never" not in text


def test_script_rejects_bad_delay_and_framing_without_request(mokksy: MokksyClient) -> None:
    # [PY-43]
    with pytest.raises(ValueError):
        StreamScript().chunk("a", delay=-1)
    with pytest.raises(TypeError):
        StreamScript().abort(delay="1")  # pyright: ignore[reportArgumentType]
    with pytest.raises(ValueError):
        mokksy.stream(unique_path()).framing("xml")  # pyright: ignore[reportArgumentType]


def test_stream_stub_is_a_stub(mokksy: MokksyClient) -> None:
    # [PY-50]
    path = unique_path()
    mokksy.stream(path).header("x-k", "v").reply_error(418, "teapot")
    assert httpx.post(f"{mokksy.base_url}{path}", headers={"x-k": "v"}).status_code == 418


def open_live(mokksy: MokksyClient, framing: Framing = Framing.SSE) -> tuple[Consumer, LiveStream]:
    path = unique_path()
    mokksy.stream(path).framing(framing).reply_live()
    c = consume(mokksy, path)
    return c, mokksy.await_live_stream(path, 5)


def test_live_chunk_error_close(mokksy: MokksyClient) -> None:
    # [PY-50, CLIENT-61, CLIENT-63]
    c, live = open_live(mokksy)
    live.chunk("hi").chunk({"n": 1}, event="m").error("bad")
    live.close()
    assert c.finish() == 'data: hi\n\nevent: m\ndata: {"n":1}\n\nevent: error\ndata: bad\n\n'
    assert c.error is None


def test_live_ndjson(mokksy: MokksyClient) -> None:
    # [CLIENT-61]
    c, live = open_live(mokksy, Framing.NDJSON)
    live.chunk({"n": 1})
    live.close()
    assert c.finish() == '{"n":1}\n'


def test_none_is_sent_as_json_null_by_scripts_and_live_streams(mokksy: MokksyClient) -> None:
    # [CLIENT-60, CLIENT-61]
    path = unique_path()
    mokksy.stream(path).framing(Framing.NDJSON).reply_script(StreamScript().chunk(None))
    assert consume(mokksy, path).finish() == "null\n"
    c, live = open_live(mokksy, Framing.NDJSON)
    live.chunk(None)
    live.close()
    assert c.finish() == "null\n"


def test_live_abort_drops_connection(mokksy: MokksyClient) -> None:
    # [CLIENT-63]
    c, live = open_live(mokksy)
    live.abort()
    c.finish()
    assert isinstance(c.error, httpx.RemoteProtocolError | httpx.ReadError)


def test_command_after_close_is_rejected(mokksy: MokksyClient) -> None:
    # [CLIENT-63, SRV-113]
    c, live = open_live(mokksy)
    live.close()
    c.finish()
    with pytest.raises(MokksyError, match="404"):
        live.chunk("late")


def test_command_for_unknown_stream_is_rejected(mokksy: MokksyClient) -> None:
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
        with MokksyClient.connect(f"http://127.0.0.1:{server.server_port}") as client:
            LiveStream(client, "no/such id?x").close()
    finally:
        server.shutdown()
        server.server_close()
    assert paths == ["/__mokksy/streams/no%2Fsuch%20id%3Fx/commands"]


def test_await_times_out_when_nothing_opens(mokksy: MokksyClient) -> None:
    # [CLIENT-62]
    started = time.monotonic()
    with pytest.raises(MokksyError, match="No live stream opened"):
        mokksy.await_live_stream(unique_path(), 0.2)
    assert time.monotonic() - started < 1


def test_await_rejects_bad_timeout_without_request() -> None:
    # [PY-43]
    client = MokksyClient("http://127.0.0.1:1")  # a request would raise MokksyError, not the expected error
    with pytest.raises(ValueError):
        client.await_live_stream("/x", -1)
    with pytest.raises(TypeError):
        client.await_live_stream("/x", "1")  # pyright: ignore[reportArgumentType]


def test_await_zero_timeout_never_polls() -> None:
    # [CLIENT-62]
    with pytest.raises(MokksyError, match="No live stream opened"):
        MokksyClient("http://127.0.0.1:1").await_live_stream("/x", 0)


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
    with stalled_admin(send_headers) as url, MokksyClient.connect(url) as client:
        started = time.monotonic()
        with pytest.raises(MokksyError, match="No live stream opened"):
            client.await_live_stream("/events", 0.2)
        assert time.monotonic() - started < 1


@pytest.mark.parametrize("timeout", [1, 1e300])  # 1e300 must not overflow the wait
def test_admin_error_is_not_reported_as_timeout(fake_admin: Callable[[dict[str, int]], str], timeout: float) -> None:
    # [CLIENT-62]
    with (
        MokksyClient.connect(fake_admin({"/__mokksy/streams": 500})) as client,
        pytest.raises(MokksyError, match="500"),
    ):
        client.await_live_stream("/events", timeout)


def test_unreachable_admin_is_not_reported_as_timeout() -> None:
    # [CLIENT-62]
    with pytest.raises(MokksyError) as e:
        MokksyClient("http://127.0.0.1:1").await_live_stream("/events", 1)
    assert "No live stream opened" not in str(e.value)


def test_scopes_await_their_own_stream_on_the_same_path(mokksy_server: MokksyClient) -> None:
    # [CLIENT-50, PY-50]
    path = unique_path()
    with mokksy_server.scope() as a, mokksy_server.scope() as b:
        a.stream(path).reply_live()
        b.stream(path).reply_live()
        ca, cb = consume(a, path), consume(b, path)
        la, lb = a.await_live_stream(path, 5), b.await_live_stream(path, 5)
        assert la.id != lb.id
        la.chunk("A").close()
        lb.chunk("B").close()
        assert ca.finish() == "data: A\n\n"
        assert cb.finish() == "data: B\n\n"


def test_scope_close_ends_live_streams(mokksy_server: MokksyClient) -> None:
    # [SRV-115, PY-50]
    path = unique_path()
    with mokksy_server.scope() as scope:
        scope.stream(path).reply_live()
        c = consume(scope, path)
        scope.await_live_stream(path, 5)
    c.finish()
    assert c.error is None
