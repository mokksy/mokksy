import copy
import json
import os
import sys
import time
from collections.abc import Callable, Mapping, Sequence
from typing import Protocol, Self, overload

from mokksy._duration import require_duration, to_ms
from mokksy._errors import MokksyError
from mokksy._events import DEFAULT_AWAIT, Event, EventQuery, pause, within
from mokksy._journal import RecordedRequest, describe_misses
from mokksy._json import JsonValue
from mokksy._match import Match, matcher
from mokksy._reply import (
    NO_DATA,
    Absent,
    given,
    json_body,
    require_count,
    require_int,
    require_status,
    retry_after_headers,
)

_NO_BODY_STATUSES = frozenset({204, 205, 304})
_PACKAGE = os.path.dirname(__file__) + os.sep


class StubAdmin(Protocol):
    """What stubs and their connections need from the client: registration, their journal, removal and streams."""

    def register(self, stub: Mapping[str, JsonValue] | str) -> "RegisteredStub":
        """Registers a stub from a mapping or raw JSON."""
        raise NotImplementedError

    def requests(self, stub_id: str | None = None) -> list[RecordedRequest]:
        """Recorded requests, optionally only those matched by `stub_id`."""
        raise NotImplementedError

    def unmatched_requests(self, closest_stub_id: str | None = None) -> list[RecordedRequest]:
        """Requests no stub matched, optionally only those closest to `closest_stub_id`."""
        raise NotImplementedError

    def unmatched_with_note(
        self, closest_stub_id: str | None = None, timeout: float | None = None
    ) -> tuple[list[RecordedRequest], str]:
        """`unmatched_requests`, with a line on how many the journal dropped, if any."""
        raise NotImplementedError

    def match_count(self, stub_id: str, timeout: float | None = None) -> int:
        """How many requests `stub_id` matched, within `timeout` seconds if given."""
        raise NotImplementedError

    def remove_stub(self, id: str) -> bool:
        """Removes the stub; `False` if it was already gone."""
        raise NotImplementedError

    def _await_connection_id(self, stub_id: str, timeout: float) -> str:
        """The id of the next connection `stub_id` opened, waiting up to `timeout` seconds for it."""
        raise NotImplementedError

    def stream_command(
        self, id: str, action: str, data: JsonValue | Absent = NO_DATA, *, fields: Mapping[str, JsonValue] | None = None
    ) -> None:
        """Sends a command to the open connection `id`."""
        raise NotImplementedError

    def await_event[E: Event](self, query: EventQuery[E], timeout: float = DEFAULT_AWAIT) -> E:
        """The first event that meets the query."""
        raise NotImplementedError


class RegisteredStub:
    """A stub registered on the server. Counts come from the journal, so they survive a `once` stub being consumed."""

    def __init__(self, admin: StubAdmin, id: str, name: str | None = None) -> None:
        self._admin = admin
        self._id = id
        self.name = name

    @property
    def id(self) -> str:
        return self._id

    def match_count(self) -> int:
        """How many requests this stub served."""
        return self._admin.match_count(self._id)

    def requests(self) -> list[RecordedRequest]:
        """The requests this stub served that the journal still holds."""
        return self._admin.requests(self._id)

    def remove(self) -> bool:
        """Removes the stub; `False` if it was already gone."""
        return self._admin.remove_stub(self._id)

    def verify(self, times: int) -> None:
        """Raises `AssertionError` unless the stub served exactly `times` requests, listing the near misses."""
        self._check(times, at_least=False)

    def verify_at_least(self, times: int) -> None:
        """As [verify], but passes when the stub served `times` requests or more."""
        self._check(times, at_least=True)

    def verify_never(self) -> None:
        """`verify(0)`."""
        self.verify(0)

    def _check(self, times: int, *, at_least: bool) -> None:
        _require_times(times)
        actual = self.match_count()
        if actual < times if at_least else actual != times:
            raise self._mismatch(actual, times, self._admin.unmatched_with_note(self._id), at_least=at_least)

    def await_requests(self, times: int, timeout: float = DEFAULT_AWAIT) -> None:
        """Waits up to `timeout` seconds until this stub has served at least `times` requests; raises like [verify]."""
        _require_times(times)
        require_duration(timeout)  # validates before any request
        deadline = time.monotonic() + timeout
        while True:
            sent_at = time.monotonic()
            actual = within(deadline - sent_at, lambda t: self._admin.match_count(self._id, t))
            if actual >= times:
                return
            if sent_at >= deadline:
                # a lookup that fails here must not hide the failed count
                try:
                    near_misses = within(0, lambda t: self._admin.unmatched_with_note(self._id, t))
                except (AssertionError, MokksyError):
                    near_misses = None
                raise self._mismatch(actual, times, near_misses)
            pause(deadline)

    def _mismatch(
        self,
        actual: int,
        times: int,
        near_misses: tuple[list[RecordedRequest], str] | None,
        *,
        at_least: bool = False,
    ) -> AssertionError:
        who = f"{self._id} ({self.name})" if self.name else self._id
        failure = f"Stub {who} served {actual} request(s), expected {'at least ' if at_least else ''}{times}"
        if near_misses is None:
            return AssertionError(f"{failure}; the unmatched requests could not be listed")
        closest, note = near_misses
        misses = describe_misses(closest)
        near = (
            f"Unmatched requests that came closest:\n{misses}"
            if misses
            else "no unmatched request came close to this stub"
        )
        return AssertionError(f"{failure}; {near}{note}")


def _require_times(times: int) -> None:
    require_count(times, "times")


def _call_site() -> str:
    """The first line outside this package: where the test created the builder."""
    frame = sys._getframe()  # pyright: ignore[reportPrivateUsage]
    while frame.f_back and frame.f_code.co_filename.startswith(_PACKAGE):
        frame = frame.f_back
    return f"{frame.f_code.co_filename}:{frame.f_lineno}"


class LiveStub[C](RegisteredStub):
    """A registered stub that holds its connections open, so the test can drive them.

    ```python
    events = mokksy.sse("/events").reply_live()
    # ... the client connects
    events.await_connection(5).send("hi")
    ```
    """

    def __init__(self, admin: StubAdmin, id: str, name: str | None, connect: Callable[[StubAdmin, str], C]) -> None:
        super().__init__(admin, id, name)
        self._connect = connect

    def await_connection(self, timeout: float) -> C:
        """Waits up to `timeout` seconds for a connection this stub opened and returns it; raises [MokksyError] on
        expiry.

        Each connection is returned once, the oldest first, so a second call waits for the client to connect again.
        Only connections still open are seen, not one that has already closed. Roughly bounds the whole wait, including
        a stalled admin response. `timeout=0` never polls and always raises.
        """
        return self._connect(self._admin, self._admin._await_connection_id(self._id, timeout))  # pyright: ignore[reportPrivateUsage]


class Stub:
    """A stub under construction: what it matches and how it is served. A `reply*` method of a subclass registers it
    and returns the [RegisteredStub].

    Builders are immutable: every other method returns a changed copy, so one can be reused.
    """

    def __init__(self, admin: StubAdmin, path: str, method: str | None = "POST") -> None:
        """`method` is `None` to match any."""
        self._admin = admin
        self._path = path
        self._method = method
        self._matches: tuple[JsonValue, ...] = ()
        # the condition each single-valued matcher added, by pointer
        self._shortcuts: dict[str, JsonValue] = {}
        self._headers: dict[str, str] = {}
        self._query: dict[str, str] = {}
        self._body_contains: tuple[str, ...] = ()
        self._once = False
        self._priority: int | None = None
        self._name: str | None = None
        self._record_response: bool | None = None
        self._track()

    def _unfinished(self) -> "dict[Stub, str] | None":
        """The builders of a scope that are neither extended nor answered, each with where it was created."""
        return getattr(self._admin, "_unfinished", None)

    def _track(self) -> None:
        if (unfinished := self._unfinished()) is not None:
            unfinished[self] = _call_site()

    def _finish(self) -> None:
        if (unfinished := self._unfinished()) is not None:
            unfinished.pop(self, None)

    def _copy(self, **changes: object) -> Self:
        """This builder with `changes`. The copy is shallow: replace a collection, never mutate it."""
        stub = copy.copy(self)
        stub.__dict__.update(changes)
        self._finish()
        stub._track()
        return stub

    def _copy_as[S: Stub](self, kind: type[S], **changes: object) -> S:
        """[_copy], turned into another kind of builder."""
        stub = object.__new__(kind)
        stub.__dict__.update(self.__dict__, **changes)
        self._finish()
        stub._track()
        return stub

    def body(self, pointer: str, expected: JsonValue | Match) -> Self:
        """Requires the value at `pointer`, a JSON pointer into the request body with `*` and `[key=value]` filters,
        `**` and `{a,b}`, to equal a plain value or to meet a [Match]."""
        return self._copy(_matches=(*self._matches, matcher(pointer, expected)))

    def _only(self, pointer: str, expected: JsonValue | Match) -> Self:
        """As [body], replacing what an earlier call for this pointer added; backs `model` and the like."""
        condition = matcher(pointer, expected)
        previous = self._shortcuts.get(pointer)
        matches = [condition if m is previous else m for m in self._matches]
        if previous is None:
            matches.append(condition)
        return self._copy(_matches=tuple(matches), _shortcuts={**self._shortcuts, pointer: condition})

    def body_contains(self, text: str) -> Self:
        """Requires the raw request body to contain `text`."""
        return self._copy(_body_contains=(*self._body_contains, text))

    def header(self, name: str, value: str) -> Self:
        """Requires a request header with exactly this value; the name is case-insensitive."""
        return self._copy(_headers={**self._headers, name: value})

    def query(self, name: str, value: str) -> Self:
        """Requires a query parameter with exactly this value."""
        return self._copy(_query={**self._query, name: value})

    def once(self) -> Self:
        """Serves a single request, then removes the stub."""
        return self._copy(_once=True)

    def priority(self, priority: int) -> Self:
        """Breaks ties between equally specific stubs; higher wins. An error reply has priority 1 unless set."""
        require_int(priority, "priority")
        return self._copy(_priority=priority)

    def named(self, name: str) -> Self:
        """A label, unique among the stubs of its scope, used in failure messages."""
        return self._copy(_name=name)

    def record_response(self, record: bool) -> Self:
        """Whether the journal keeps the bodies of replies to this stub, and records each frame of a streamed one;
        overrides the server's `MOKKSY_JOURNAL_RESPONSES`."""
        return self._copy(_record_response=record)

    def _reply_fields(self, fields: Mapping[str, JsonValue]) -> Mapping[str, JsonValue]:
        """A reply's fields, with what the builder itself adds to every reply."""
        return fields

    def _answer(
        self,
        kind: str,
        fields: Mapping[str, JsonValue],
        *,
        delay: float = 0,
        chunk_delay: float | None = None,
        route: tuple[str, bool] | None = None,
        match: Sequence[JsonValue] = (),
        priority: int = 0,
    ) -> RegisteredStub:
        """Registers the stub with a reply of `kind`; every `reply*` method ends here.
        `route` replaces the builder's path: the path, and whether it is a regular expression."""
        reply: dict[str, JsonValue] = {"kind": kind, **self._reply_fields(fields)}
        if (delay_ms := to_ms(delay)) > 0:
            reply["delayMs"] = delay_ms
        if chunk_delay is not None and (chunk_delay_ms := to_ms(chunk_delay)) > 0:
            reply["chunkDelayMs"] = chunk_delay_ms
        stub = {**self._conditions(route or (self._path, False), match, priority), "reply": reply}
        json.dumps(stub, allow_nan=False)  # a rejected reply leaves the stub unfinished
        self._finish()
        return self._admin.register(stub)

    def _answer_live[C](
        self,
        kind: str,
        fields: Mapping[str, JsonValue],
        connect: Callable[[StubAdmin, str], C],
        *,
        delay: float = 0,
        chunk_delay: float | None = None,
    ) -> "LiveStub[C]":
        """As [_answer], for a reply whose connections the test drives."""
        stub = self._answer(kind, fields, delay=delay, chunk_delay=chunk_delay)
        return LiveStub(self._admin, stub.id, stub.name, connect)

    def _conditions(
        self, route: tuple[str, bool], match: Sequence[JsonValue], default_priority: int
    ) -> dict[str, JsonValue]:
        """The stub without its reply. Fields at their OpenAPI default are left out (SRV-144, CLIENT-66)."""
        path, path_is_regex = route
        priority = default_priority if self._priority is None else self._priority
        conditions = [*self._matches, *match]
        stub: dict[str, JsonValue] = {**given(method=self._method), "path": path}
        if path_is_regex:
            stub["pathIsRegex"] = True
        if self._headers:
            stub["headers"] = dict(self._headers)
        if self._query:
            stub["query"] = dict(self._query)
        if self._body_contains:
            stub["bodyContains"] = list(self._body_contains)
        if conditions:
            stub["match"] = conditions
        if self._once:
            stub["once"] = True
        if priority != 0:
            stub["priority"] = priority
        return stub | given(name=self._name, recordResponse=self._record_response)

    def _answer_error(
        self,
        kind: str,
        status: int,
        fields: Mapping[str, JsonValue],
        *,
        delay: float,
        route: tuple[str, bool] | None = None,
        offset: bool = False,
    ) -> RegisteredStub:
        """As [_answer], for `reply_error`: priority 1 wins against an equally specific reply. Where the replies carry a
        `stream` condition, `offset` adds an always-true one, as specificity is compared before priority."""
        require_status(status, 400)
        match: list[JsonValue] = [{"path": "method", "equals": self._method}] if offset else []
        return self._answer(
            kind,
            {"status": status, **fields},
            delay=delay,
            route=route,
            match=match,
            priority=1,
        )


class PlainStub(Stub):
    """A stub whose `reply_error` is an ordinary HTTP response."""

    @overload
    def reply_error(
        self, status: int, *, message: str, retry_after: float | None = None, delay: float = 0
    ) -> RegisteredStub: ...
    @overload
    def reply_error(
        self, status: int, *, json: JsonValue, retry_after: float | None = None, delay: float = 0
    ) -> RegisteredStub: ...
    def reply_error(
        self,
        status: int,
        *,
        message: str | None = None,
        json: JsonValue | Absent = NO_DATA,
        retry_after: float | None = None,
        delay: float = 0,
    ) -> RegisteredStub:
        """Replies with `message` as `text/plain`, or `json` as the body; `status` is 400 to 599."""
        if (message is None) == isinstance(json, Absent):
            raise ValueError("reply_error takes one of message or json")
        fields = given(
            body=message if isinstance(json, Absent) else json_body(json),
            headers=retry_after_headers(retry_after),
            contentType="text/plain" if message is not None else None,
        )
        return self._answer_error("raw", status, fields, delay=delay)


class HttpStub(PlainStub):
    """A stub of any HTTP endpoint, returned by `get`, `post` and the other verbs."""

    @overload
    def reply(
        self, *, status: int, body: str | None = None, headers: Mapping[str, str] | None = None, delay: float = 0
    ) -> RegisteredStub: ...
    @overload
    def reply(
        self, *, body: str, status: int | None = None, headers: Mapping[str, str] | None = None, delay: float = 0
    ) -> RegisteredStub: ...
    @overload
    def reply(
        self, *, headers: Mapping[str, str], status: int | None = None, body: str | None = None, delay: float = 0
    ) -> RegisteredStub: ...
    def reply(
        self,
        *,
        status: int | None = None,
        body: str | None = None,
        headers: Mapping[str, str] | None = None,
        delay: float = 0,
    ) -> RegisteredStub:
        """A reply as given: `body` is sent as is, as `application/json` unless `headers` has a `content-type`."""
        if status is None and body is None and not headers:
            raise ValueError("an empty reply: give at least one of status, body, headers")
        return self._raw(status, body, headers, delay)

    def reply_text(
        self, text: str, *, status: int = 200, headers: Mapping[str, str] | None = None, delay: float = 0
    ) -> RegisteredStub:
        """`text/plain`."""
        return self._raw(status, text, headers, delay, content_type="text/plain")

    def reply_json(
        self, value: JsonValue, *, status: int = 200, headers: Mapping[str, str] | None = None, delay: float = 0
    ) -> RegisteredStub:
        """`application/json`; raises `ValueError` for NaN or infinity."""
        return self._raw(status, json_body(value), headers, delay)

    def reply_status(
        self, status: int, *, headers: Mapping[str, str] | None = None, delay: float = 0
    ) -> RegisteredStub:
        """A status and no body."""
        return self._raw(status, None, headers, delay)

    def _raw(
        self,
        status: int | None,
        body: JsonValue,
        headers: Mapping[str, str] | None,
        delay: float,
        *,
        content_type: str | None = None,
    ) -> RegisteredStub:
        if status is not None:
            require_status(status)
            if body is not None and status in _NO_BODY_STATUSES:
                raise ValueError(f"status {status} cannot carry a body")
        fields = given(
            status=None if status == 200 else status,
            body=body,
            headers=dict(headers) if headers else None,
            contentType=content_type,
        )
        return self._answer("raw", fields, delay=delay)


def stream_is(value: bool, when_missing: bool) -> JsonValue:
    """Matches the request's `stream` flag; `when_missing` is the API's default, which an absent flag also satisfies."""
    if when_missing == value:
        return {"path": "/stream", "equalsOrMissing": value}
    return {"path": "/stream", "equals": value}
