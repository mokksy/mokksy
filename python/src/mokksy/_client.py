import json
import logging
import os
import re
import socket
import threading
import time
import uuid
from collections.abc import Callable, Mapping
from contextlib import suppress
from functools import partial
from types import TracebackType
from typing import Any, Self
from urllib.parse import quote

import httpx

from mokksy._a2a import A2AStub
from mokksy._admin_models import KindInfo, StreamInfo, StubCreated, StubInfo
from mokksy._admin_wire import from_wire
from mokksy._anthropic import Anthropic
from mokksy._duration import require_duration, to_ms
from mokksy._errors import MokksyError
from mokksy._events import DEFAULT_AWAIT, Event, EventQuery, event_lines, pause, within
from mokksy._gemini import Gemini
from mokksy._journal import RecordedRequest, describe_misses
from mokksy._json import JsonValue
from mokksy._mcp import McpStub
from mokksy._ollama import Ollama
from mokksy._openai import OpenAI
from mokksy._reply import NO_DATA, Absent, require_count
from mokksy._server import launch, require_http_url
from mokksy._streams import LiveStream, StreamStub
from mokksy._stub import HttpStub, RegisteredStub, Stub
from mokksy._websockets import WebSocketConnection, WebSocketStub

_log = logging.getLogger("mokksy")


def _require_ok(response: httpx.Response, what: str, *, also: tuple[int, ...] = ()) -> None:
    if not response.is_success and response.status_code not in also:
        raise MokksyError(f"{what}: {response.status_code} {response.text}")


class MokksyScope:
    """A view of a server with stubs and a request journal of its own, from [Mokksy.scope]; a [Mokksy] can be used
    wherever one is expected.
    """

    def __init__(
        self,
        base_url: str,
        *,
        scope: str | None = None,
        http: httpx.Client | None = None,
        stop: Callable[[], None] | None = None,
    ) -> None:
        # the WebSocket connections await_web_socket has returned
        self._handed_out: set[str] = set()
        self._hand_out = threading.Lock()
        self._root = base_url.rstrip("/")
        self._scope = scope
        self._http = http or httpx.Client(timeout=30)
        self._stop = stop
        self._closed = False
        # the stub builders of a scope that are neither extended nor answered, each with where it was created
        self._unfinished: dict[Stub, str] | None = {} if scope else None

    @property
    def base_url(self) -> str:
        """Where to point the SDK under test."""
        return f"{self._root}/__scope/{self._scope}" if self._scope else self._root

    def get(self, path: str) -> HttpStub:
        """An HTTP stub: the verb and the exact path, without the query string."""
        return HttpStub(self, path, "GET")

    def post(self, path: str) -> HttpStub:
        return HttpStub(self, path, "POST")

    def put(self, path: str) -> HttpStub:
        return HttpStub(self, path, "PUT")

    def patch(self, path: str) -> HttpStub:
        return HttpStub(self, path, "PATCH")

    def delete(self, path: str) -> HttpStub:
        return HttpStub(self, path, "DELETE")

    def head(self, path: str) -> HttpStub:
        return HttpStub(self, path, "HEAD")

    def options(self, path: str) -> HttpStub:
        return HttpStub(self, path, "OPTIONS")

    def stream(self, path: str) -> StreamStub:
        """A streaming `POST` stub: a scripted stream or a live one driven from the test."""
        return StreamStub(self, path)

    def web_socket(self, path: str) -> WebSocketStub:
        """A WebSocket endpoint: `web_socket(path).on_open().reply(script)` and
        `web_socket(path).on_message().reply(script)`."""
        return WebSocketStub(self, path)

    def await_web_socket(self, path: str, timeout: float) -> WebSocketConnection:
        """Waits up to `timeout` seconds until a WebSocket is open on `path`; raises [MokksyError] on expiry.

        Returns the connection, to send to it and await its messages. This client returns each connection once, the
        oldest open one first. A client of the whole server also gets the connections of every [scope].
        Only connections still open are seen, not one that has already closed.

        ```python
        connection = mokksy.await_web_socket("/realtime", 5)
        ```
        """
        return WebSocketConnection(self, self._await_stream(path, timeout, web_socket=True, what="WebSocket"))

    def await_live_stream(self, path: str, timeout: float) -> LiveStream:
        """Waits up to `timeout` seconds for a client to open a live stream on `path`; raises [MokksyError] on expiry.

        Roughly bounds the whole wait, including a stalled admin response. `timeout=0` never polls and always
        raises. On a root client a stream on the same path from another scope or a second open stream may be
        picked: use unique paths, or a [scope].
        """
        return LiveStream(self, self._await_stream(path, timeout, web_socket=False, what="live stream"))

    def _await_stream(self, path: str, timeout: float, *, web_socket: bool, what: str) -> str:
        require_duration(timeout)  # validates before any request
        deadline = time.monotonic() + timeout
        last: httpx.TimeoutException | None = None
        while (remaining := deadline - time.monotonic()) > 0:
            try:
                # clamped: huge values overflow
                r = self._send("GET", "/__mokksy/streams", params={"path": path}, timeout=min(remaining, 3600))
            except MokksyError as e:
                if isinstance(e.__cause__, httpx.TimeoutException):
                    last = e.__cause__
                    break
                raise
            _require_ok(r, "Cannot list streams")
            streams = [from_wire(StreamInfo, s) for s in r.json()]
            for stream in streams:
                if (stream.kind is not None) != web_socket:  # only a WebSocket is listed with a kind
                    continue
                if not web_socket:
                    return stream.id
                with self._hand_out:
                    if stream.id not in self._handed_out:
                        self._handed_out.add(stream.id)
                        return stream.id
            time.sleep(min(0.02, max(0.0, deadline - time.monotonic())))
        raise MokksyError(f"No {what} opened on {path} within {timeout}s") from last

    def stream_command(
        self,
        id: str,
        action: str,
        data: JsonValue | Absent = NO_DATA,
        event: str | None = None,
        *,
        fields: Mapping[str, JsonValue] | None = None,
    ) -> None:
        """Sends a command to the open stream or WebSocket `id`; `fields` are further members of the command."""
        body: dict[str, JsonValue] = {"action": action, **(fields or {})}
        if not isinstance(data, Absent):
            body["data"] = data
        if event is not None:
            body["event"] = event
        r = self._send(
            "POST",
            f"/__mokksy/streams/{quote(id, safe='')}/commands",
            content=json.dumps(body, allow_nan=False),
            headers={"content-type": "application/json"},
        )
        if r.status_code != 204:
            raise MokksyError(f"Stream command rejected: {r.status_code} {r.text}")

    @property
    def openai(self) -> OpenAI:
        return OpenAI(self)

    @property
    def anthropic(self) -> Anthropic:
        return Anthropic(self)

    @property
    def gemini(self) -> Gemini:
        return Gemini(self)

    @property
    def ollama(self) -> Ollama:
        return Ollama(self)

    def mcp(self, path: str = "/mcp") -> McpStub:
        """MCP stubs (stateless JSON-RPC; the request `id` is echoed)."""
        return McpStub(self, path)

    def a2a(self, path: str = "/") -> A2AStub:
        """A2A JSON-RPC stubs on `POST <path>`; give each test its own path to share one server."""
        return A2AStub(self, path)

    def agent_card(self, card: Mapping[str, JsonValue], *, prefix: str = "", delay: float = 0) -> RegisteredStub:
        """Serves the agent card at `<prefix>/.well-known/agent-card.json`; raises `ValueError` if `card` is not a mapping or holds NaN or infinity."""
        if not isinstance(card, Mapping):  # pyright: ignore[reportUnnecessaryIsInstance]
            raise ValueError(f"agent_card takes a mapping that becomes a JSON object, got {card!r}")  # noqa: TRY004 [CLIENT-124]
        reply: dict[str, JsonValue] = {
            "kind": "raw",
            "body": json.dumps(dict(card), allow_nan=False, separators=(",", ":")),
        }
        if (delay_ms := to_ms(delay)) > 0:
            reply["delayMs"] = delay_ms
        return self.register({"method": "GET", "path": f"{prefix}/.well-known/agent-card.json", "reply": reply})

    def register(self, stub: Mapping[str, JsonValue] | str) -> RegisteredStub:
        """Registers a stub in the server's JSON format; text is sent verbatim so the server validates it.

        Raises `ValueError` for a mapping holding NaN or infinity, before any admin request.
        """
        text = stub if isinstance(stub, str) else json.dumps(dict(stub), allow_nan=False)
        r = self._send("POST", "/__mokksy/stubs", content=text, headers={"content-type": "application/json"})
        if r.status_code != 201:
            raise MokksyError(f"Stub rejected: {r.status_code} {r.text}")
        name = None if isinstance(stub, str) else stub.get("name")
        return RegisteredStub(self, from_wire(StubCreated, r.json()).id, name if isinstance(name, str) else None)

    def remove_stub(self, id: str) -> bool:
        """Removes the stub; `False` if it was already gone."""
        r = self._send("DELETE", f"/__mokksy/stubs/{quote(id, safe='')}")
        _require_ok(r, "Cannot remove stub", also=(404,))
        return r.status_code == 204

    def reset(self) -> None:
        """Clears stubs and the journal of this server, or only of this scope."""
        r = self._send("POST", "/__mokksy/reset")
        _require_ok(r, "Reset failed")

    def requests(self, stub_id: str | None = None) -> list[RecordedRequest]:
        """Requests the journal still holds, or only those the stub with `stub_id` served."""
        return self._journal("requests", stub_id)

    def unmatched_requests(self, closest_stub_id: str | None = None) -> list[RecordedRequest]:
        """Requests no stub matched, or only those whose closest stub was `closest_stub_id`."""
        return self._journal("unmatched", closest_stub_id)

    def unmatched_with_note(
        self, closest_stub_id: str | None = None, timeout: float | None = None
    ) -> tuple[list[RecordedRequest], str]:
        """`unmatched_requests`, with a line on how many the journal dropped, if any."""
        return self._journal_page("unmatched", closest_stub_id, timeout)

    def events[E: Event](self, query: EventQuery[E]) -> list[E]:
        """The events the journal still holds that meet the query, oldest first."""
        return self._query_events(query, query.after_seq, 0)[0]

    def await_event[E: Event](self, query: EventQuery[E], timeout: float = DEFAULT_AWAIT) -> E:
        """The first event that meets the query, waiting up to `timeout` seconds for it.

        ```python
        event = mokksy.await_event(EventQuery.request("/payments"))
        event.request.body("/amount")
        ```
        """
        return self.await_events(query, 1, timeout)[0]

    def await_events[E: Event](self, query: EventQuery[E], count: int, timeout: float = DEFAULT_AWAIT) -> list[E]:
        """The first `count` events that meet the query, oldest first, waiting up to `timeout` seconds for them.

        Raises `AssertionError` listing the latest events when the timeout passes.
        """
        require_count(count, "count")
        if count < 1:
            raise ValueError(f"count must be positive, got {count}")
        require_duration(timeout)  # validates before any request
        events, note = self._poll(query, count, timeout, stop_on_drop=False)
        if len(events) < count:
            what = f"No event {query}" if count == 1 else f"Found {len(events)} of {count} events {query}"
            raise AssertionError(f"{what} within {timeout}s; {self._latest_events()}{note}")
        return events[:count]

    def verify_events(self, query: EventQuery[Any], times: int) -> None:
        """Raises `AssertionError` on another count of events, or if events that could meet the query were dropped."""
        require_count(times, "times")
        events, _, note = self._query_events(query, query.after_seq, 0)
        if len(events) != times or note:
            raise AssertionError(f"Events {query}: expected {times}, found {len(events)}{event_lines(events)}{note}")

    def verify_no_events(self, query: EventQuery[Any], during: float) -> None:
        """Raises `AssertionError` if an event meets the query, now or within `during` seconds, or if events that
        could meet it were dropped from the journal."""
        require_duration(during)
        events, note = self._poll(query, 1, during, stop_on_drop=True)
        if events or note:
            raise AssertionError(f"Expected no event {query}{event_lines(events)}{note}")

    def verify_order(self, *queries: EventQuery[Any]) -> None:
        """Raises `AssertionError` unless each query has an event after the one matched by the previous query.

        Other events in between are allowed.

        ```python
        mokksy.verify_order(EventQuery.request("/authorize"), EventQuery.request("/capture"))
        ```
        """
        self._in_order(queries, 0)

    def await_order(self, *queries: EventQuery[Any], timeout: float = DEFAULT_AWAIT) -> list[Event]:
        """As `verify_order`, waiting for events that have not happened yet; all queries share the one `timeout`.

        Returns the matched events, one per query.

        ```python
        request, response = mokksy.await_order(EventQuery.request("/payments"), EventQuery.response().status(202))
        ```
        """
        require_duration(timeout)  # validates before any request
        return self._in_order(queries, timeout)

    def _in_order(self, queries: tuple[EventQuery[Any], ...], timeout: float) -> list[Event]:
        deadline = time.monotonic() + timeout
        matched: list[Event] = []
        for query in queries:
            seq = matched[-1].seq if matched else 0
            # negative once over: the requests of all queries share the one second of grace
            left = deadline - time.monotonic()
            next_query = query.after_position(max(seq, query.after_seq))
            if timeout:
                events, note = self._poll(next_query, 1, left, stop_on_drop=False)
            else:  # not waiting: the request has no deadline of an elapsed wait
                events, _, note = self._query_events(next_query, next_query.after_seq, 1)
            if not events:
                after = f" after #{seq}" if seq else ""
                within_timeout = f" within {timeout}s" if timeout else ""
                unknown = f"{note}, so the result is unknown" if note else ""
                raise AssertionError(f"No event {query}{after}{within_timeout}; {self._latest_events()}{unknown}")
            matched.append(events[0])
        return matched

    def _query_events[E: Event](
        self, query: EventQuery[E], after: int, limit: int, timeout: float | None = None
    ) -> tuple[list[E], int, str]:
        """Events, the journal's newest `seq`, and a line on dropped events, empty if none."""
        r = self._send(
            "POST",
            "/__mokksy/events/query",
            content=json.dumps(query.to_wire(after, limit), allow_nan=False),
            headers={"content-type": "application/json"},
            timeout=timeout,
        )
        _require_ok(r, "Cannot query events")
        last_seq = r.headers.get("mokksy-journal-last-seq", "")
        if not re.fullmatch(r"[0-9]+", last_seq):
            raise MokksyError(f"The server sent no valid mokksy-journal-last-seq header: {last_seq!r}")
        dropped = r.headers.get("mokksy-journal-dropped-through")
        note = f"\nEvents up to #{dropped} were dropped from the journal" if dropped else ""
        return query.filter([Event.from_wire(e) for e in r.json()]), int(last_seq), note

    def _poll[E: Event](
        self, query: EventQuery[E], count: int, timeout: float, *, stop_on_drop: bool
    ) -> tuple[list[E], str]:
        """Queries until `count` events meet the query or `timeout` passed before the last query; with
        `stop_on_drop`, also until events are dropped."""
        deadline = time.monotonic() + timeout
        events: list[E] = []
        cursor = query.after_seq
        note = ""
        while True:
            sent_at = time.monotonic()
            found, last_seq, dropped = within(
                deadline - sent_at, partial(self._query_events, query, cursor, count - len(events))
            )
            events.extend(found)
            note = note or dropped  # a later query starts past the drop and no longer reports it
            if len(events) >= count or (stop_on_drop and note) or sent_at >= deadline:
                return events, note
            # only what arrives from now on: the earlier events are already collected or do not meet the query
            cursor = max(last_seq, cursor)
            pause(deadline)

    def _latest_events(self) -> str:
        try:
            events = within(0, lambda t: self._query_events(EventQuery.any(), 0, 0, t))[0]
        except (AssertionError, MokksyError):
            return "the events could not be listed"
        return f"the latest events:{event_lines(events[-10:])}" if events else "no events were recorded"

    def match_count(self, stub_id: str, timeout: float | None = None) -> int:
        """How many requests the stub served; unlike the stub itself, this still counts after it is consumed."""
        r = self._send("GET", "/__mokksy/requests", params={"stub": stub_id}, timeout=timeout)
        _require_ok(r, "Cannot read requests")
        count = r.headers.get("x-mokksy-count", "")
        if not re.fullmatch(r"[0-9]+", count):
            raise MokksyError(f"The server sent no valid x-mokksy-count header: {count!r}")
        return int(count)

    def stubs(self) -> list[StubInfo]:
        """Registered stubs in registration order with their match counts (this scope only, on a scope)."""
        r = self._send("GET", "/__mokksy/stubs")
        _require_ok(r, "Cannot list stubs")
        return [from_wire(StubInfo, s) for s in r.json()]

    def get_stub(self, id: str) -> StubInfo | None:
        """The stub as listed by [stubs], or `None` once it is removed or consumed."""
        r = self._send("GET", f"/__mokksy/stubs/{quote(id, safe='')}")
        _require_ok(r, "Cannot read stub", also=(404,))
        return None if r.status_code == 404 else from_wire(StubInfo, r.json())

    def kinds(self) -> list[KindInfo]:
        """The `reply` kinds the server registers and the fields each one reads."""
        r = self._send("GET", "/__mokksy/kinds")
        _require_ok(r, "Cannot list kinds")
        return [from_wire(KindInfo, k) for k in r.json()]

    def verify_no_unexpected_requests(self) -> None:
        """Raises `AssertionError` listing the requests no stub matched, or if the journal dropped any of them.

        Unmatched WebSocket messages are not counted: use `verify_no_unexpected_messages`.
        """
        unmatched, note = self.unmatched_with_note()
        if note or unmatched:
            raise AssertionError(f"Unexpected requests:\n{describe_misses(unmatched)}{note}")

    def verify_no_unexpected_messages(self) -> None:
        """Raises `AssertionError` listing the WebSocket messages no stub matched, or if the journal dropped any.

        >>> mokksy.verify_no_unexpected_messages()  # doctest: +SKIP
        """
        unmatched, note = self._journal_page("unmatched/messages", what="messages")
        if note or unmatched:
            raise AssertionError(f"Unexpected messages:\n{describe_misses(unmatched)}{note}")

    def verify_no_unmatched_stubs(self) -> None:
        """Raises `AssertionError` if a registered stub has not matched any request since the journal was cleared."""
        lines = [
            f"  {s.id}{f' ({s.name})' if s.name else ''} {s.method or ''} {s.path}"
            for s in self.stubs()
            if s.match_count == 0
        ]
        if lines:
            raise AssertionError("Stubs that matched no request:\n" + "\n".join(lines))

    def close(self) -> None:
        """Resets a scope. On a root, stops a server this client launched and leaves a connected one running.

        A scope with an unfinished stub builder is reset first, then raises [MokksyError] naming where it was created.
        """
        if self._closed:
            return
        self._release()
        if unfinished := self._unfinished_message():
            raise MokksyError(unfinished)

    def _release(self) -> None:
        if self._scope:
            self.reset()
        else:
            try:
                if self._stop:
                    self._stop()
            finally:
                self._http.close()
        self._closed = True

    def _unfinished_message(self) -> str | None:
        if not self._unfinished:
            return None
        lines = "".join(f"\n  {created}" for created in self._unfinished.values())
        return f"Unfinished stub: a builder was neither extended nor answered, created{lines}"

    def __enter__(self) -> Self:
        return self

    def __exit__(
        self, exc_type: type[BaseException] | None, exc: BaseException | None, tb: TracebackType | None
    ) -> None:
        if self._closed:
            return
        try:
            self._release()
        except Exception as e:
            if exc is None:
                raise
            exc.add_note(f"close() also failed: {e!r}")  # the body's exception stays the primary one
        if unfinished := self._unfinished_message():
            if exc is None:
                raise MokksyError(unfinished)
            _log.warning(unfinished)

    def _journal(self, endpoint: str, stub_id: str | None = None) -> list[RecordedRequest]:
        return self._journal_page(endpoint, stub_id)[0]

    def _journal_page(
        self, endpoint: str, stub_id: str | None = None, timeout: float | None = None, *, what: str = "requests"
    ) -> tuple[list[RecordedRequest], str]:
        """The entries, and a note on the unmatched ones the journal dropped, as the server reports on `/unmatched`."""
        params = {"stub": stub_id} if stub_id is not None else None
        r = self._send("GET", f"/__mokksy/{endpoint}", params=params, timeout=timeout)
        _require_ok(r, f"Cannot read {endpoint}")
        entries = [RecordedRequest.from_wire(entry) for entry in r.json()]
        dropped = r.headers.get("mokksy-journal-dropped-unmatched")
        return entries, f"\n{dropped} unmatched {what} were dropped from the journal" if dropped else ""

    def _send_within(self, request: httpx.Request, timeout: float) -> httpx.Response:
        """Sends `request`, allowing `timeout` seconds in total: httpx applies its own timeout to each read.

        shortcut: connecting and reading the headers still have a timeout each; bound them too if a server ever
        trickles its headers.
        """
        deadline = time.monotonic() + timeout
        expired = threading.Event()
        response = self._http.send(request, stream=True)
        connection = response.extensions["network_stream"].get_extra_info("socket")

        def stop() -> None:
            expired.set()
            with suppress(OSError):  # already closed
                connection.shutdown(socket.SHUT_RDWR)  # unlike close(), this wakes a blocked read

        timer = threading.Timer(max(0.0, deadline - time.monotonic()), stop)
        timer.daemon = True
        timer.start()
        try:
            response.read()
        except httpx.HTTPError:
            if not expired.is_set():
                raise
        finally:
            timer.cancel()
            response.close()
        # also when the read ended normally: a body without a length just looks shorter
        if expired.is_set():
            raise httpx.ReadTimeout("the response took too long", request=request)
        return response

    def _send(
        self,
        method: str,
        path: str,
        *,
        params: dict[str, str] | None = None,
        content: str | None = None,
        headers: dict[str, str] | None = None,
        timeout: float | None = None,
    ) -> httpx.Response:
        query = ({"scope": self._scope} if self._scope else {}) | (params or {})
        request = self._http.build_request(
            method,
            self._root + path,
            params=query or None,
            content=content,
            headers=headers,
            timeout=httpx.USE_CLIENT_DEFAULT if timeout is None else timeout,
        )
        try:
            return self._http.send(request) if timeout is None else self._send_within(request, timeout)
        except httpx.HTTPError as e:
            # await_live_stream relies on this `__cause__` chain to tell timeouts from other failures
            raise MokksyError(f"{method} {path} failed: {e!r}") from e


class Mokksy(MokksyScope):
    """Registers stubs and reads the request journal of a running `mokksy`.

    ```python
    with Mokksy.open() as mokksy:
        mokksy.get("/inventory").reply_json({"available": 3})
        httpx.get(f"{mokksy.base_url}/inventory")
    ```

    Create it with [start], [connect] or [open].
    """

    @classmethod
    def start(cls, *, binary: str | os.PathLike[str] | None = None, timeout: float = 10.0) -> Self:
        """Launches a local server on an ephemeral port and waits up to `timeout` seconds for its readiness line.
        Closing the client stops it.

        The executable is `binary`, else `MOKKSY_BIN`, else a Cargo build under `rust/target` found from the working
        directory upwards, the wheel's executable, or `mokksy` on `PATH`.
        """
        root, stop = launch(binary, timeout)
        return cls(root, stop=stop)

    @classmethod
    def connect(cls, url: str) -> Self:
        """Connects to a running server, failing with [MokksyError] unless its health check answers within 5 s."""
        require_http_url(url)
        client = cls(url)
        try:
            health = client._http.get(f"{client._root}/__mokksy/health", timeout=5)
        except httpx.HTTPError as e:
            client._http.close()
            raise MokksyError(f"Cannot reach mokksy at {url}: {e!r}") from e
        if not health.is_success:
            client._http.close()
            raise MokksyError(f"Cannot reach mokksy at {url}: health check returned {health.status_code}")
        return client

    @classmethod
    def open(cls, *, url: str | None = None, binary: str | os.PathLike[str] | None = None) -> Self:
        """Connects to `url` (else `MOKKSY_URL`), or launches a local server. Explicit settings beat the environment."""
        target = url if url is not None else os.environ.get("MOKKSY_URL") or None  # empty env counts as unset
        return cls.connect(target) if target is not None else cls.start(binary=binary)

    def scope(self) -> MokksyScope:
        """A private view of the same server: its stubs answer only requests sent to its `base_url`, and its
        journal and verifications cover only those. Closing it resets the scope."""
        return MokksyScope(self._root, scope=str(uuid.uuid4()), http=self._http)
