import copy
import json
import re
import time
from collections.abc import Mapping
from typing import Literal, Protocol, Self

from mokksy._duration import to_ms
from mokksy._errors import MokksyError
from mokksy._events import DEFAULT_AWAIT, pause, within
from mokksy._journal import RecordedRequest, describe_misses
from mokksy._json import JsonValue

type Method = Literal["GET", "POST", "PUT", "PATCH", "DELETE", "HEAD", "OPTIONS"]

_NO_BODY_STATUSES = frozenset({204, 205, 304})


class StubAdmin(Protocol):
    """What stubs need from the client: registration, their own journal and removal."""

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
        _require_times(times)
        actual = self.match_count()
        if actual != times:
            raise self._mismatch(actual, times, self._admin.unmatched_with_note(self._id))

    def await_requests(self, times: int, timeout: float = DEFAULT_AWAIT) -> None:
        """Waits up to `timeout` seconds until this stub has served at least `times` requests; raises like [verify]."""
        _require_times(times)
        to_ms(timeout)  # validates before any request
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
        self, actual: int, times: int, near_misses: tuple[list[RecordedRequest], str] | None
    ) -> AssertionError:
        who = f"{self._id} ({self.name})" if self.name else self._id
        failure = f"Stub {who} served {actual} request(s), expected {times}"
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
    if isinstance(times, bool) or not isinstance(times, int):  # pyright: ignore[reportUnnecessaryIsInstance]
        raise TypeError(f"times must be an integer, got {times!r}")
    if times < 0:
        raise ValueError(f"times must be non-negative, got {times}")


def raw_fields(status: int, body: str, content_type: str) -> dict[str, JsonValue]:
    """The `raw` reply fields that differ from the defaults: `200` and `application/json`."""
    fields: dict[str, JsonValue] = {"body": body}
    if status != 200:
        fields["status"] = status
    if content_type != "application/json":
        fields["contentType"] = content_type
    return fields


def stream_is(value: bool, when_missing: bool) -> JsonValue:
    """Matches the request's `stream` flag; `when_missing` is the API's default, which an absent flag also satisfies."""
    if when_missing == value:
        return {"path": "/stream", "equalsOrMissing": value}
    return {"path": "/stream", "equals": value}


class Stub:
    """A stub under construction; a `reply*` method registers it and returns the [RegisteredStub].

    Builders are immutable: every other method returns a changed copy, so one can be reused.
    """

    _error_priority = 0
    """Stream-aware builders raise this: their replies carry a `stream` condition, which would outrank an error."""

    def __init__(self, admin: StubAdmin, method: str, path: str) -> None:
        self._admin = admin
        self._method = method
        self._path = path
        self._match: tuple[JsonValue, ...] = ()
        self._headers: dict[str, str] = {}
        self._body_contains: tuple[str, ...] = ()
        self._once = False
        self._record_response: bool | None = None
        self._delay_ms = 0
        self._chunk_delay_ms = 0

    def _copy(self, **changes: object) -> Self:
        """This builder with `changes`, of the same class. The copy is shallow: replace a collection, never mutate it."""
        stub = copy.copy(self)
        stub.__dict__.update(changes)
        return stub

    def _add_match(self, matcher: JsonValue) -> Self:
        return self._copy(_match=(*self._match, matcher))

    def match_equals(self, path: str, value: JsonValue) -> Self:
        """Matches the JSON value at `path`, a JSON pointer into the request body with `*` and `[key=value]` filters, `**` and `{a,b}`.

        Raises `ValueError` for `None`: the server reads `equals: null` as absent, so it cannot match JSON null.
        """
        if value is None:
            raise ValueError("match_equals cannot match JSON null: the server reads `equals: null` as absent")
        return self._add_match({"path": path, "equals": value})

    def match_contains(self, path: str, text: str) -> Self:
        return self._add_match({"path": path, "contains": text})

    def match_near(self, path: str, value: float, epsilon: float | None = None) -> Self:
        """Matches a number within `epsilon` (server default `1e-6`) of `value`."""
        matcher: dict[str, JsonValue] = {"path": path, "near": value}
        if epsilon is not None and epsilon != 1e-6:
            matcher["epsilon"] = epsilon
        return self._add_match(matcher)

    def header(self, name: str, value: str) -> Self:
        """Requires a request header with exactly this value; the name is case-insensitive."""
        return self._copy(_headers={**self._headers, name: value})

    def body_contains(self, text: str) -> Self:
        return self._copy(_body_contains=(*self._body_contains, text))

    def once(self) -> Self:
        """Serves a single request, then removes the stub."""
        return self._copy(_once=True)

    def record_response(self, record: bool) -> Self:
        """Whether the journal keeps the bodies of replies to this stub, and records each frame of a streamed one;
        overrides the server's `MOKKSY_JOURNAL_RESPONSES`."""
        return self._copy(_record_response=record)

    def delay(self, seconds: float) -> Self:
        return self._copy(_delay_ms=to_ms(seconds))

    def delay_between_chunks(self, seconds: float) -> Self:
        return self._copy(_chunk_delay_ms=to_ms(seconds))

    def reply_error(self, status: int, body: str, content_type: str = "application/json") -> RegisteredStub:
        # Specificity is compared before priority: an always-true condition offsets the `stream` condition of the replies.
        offset: list[JsonValue] = [{"path": "method", "equals": self._method}] if self._error_priority else []
        return self._reply("raw", raw_fields(status, body, content_type), offset, self._error_priority)

    def _reply(
        self,
        kind: str,
        fields: Mapping[str, JsonValue],
        extra_match: list[JsonValue] | None = None,
        priority: int = 0,
        path_suffix: str = "",
    ) -> RegisteredStub:
        match = [*self._match, *(extra_match or [])]
        respond: dict[str, JsonValue] = {"kind": kind}
        if self._delay_ms > 0:
            respond["delayMs"] = self._delay_ms
        if self._chunk_delay_ms > 0:
            respond["chunkDelayMs"] = self._chunk_delay_ms
        # a suffix that is a group, such as `:(a|b)`, is a regex; the path before it is matched literally
        regex = path_suffix.startswith(":(")
        path = re.sub(r"[.*+?^${}()|\[\]\\]", r"\\\g<0>", self._path) if regex else self._path
        stub: dict[str, JsonValue] = {"method": self._method, "path": path + path_suffix}
        if regex:
            stub["pathIsRegex"] = True
        # Fields at their OpenAPI default are left out (SRV-144, CLIENT-66).
        if self._headers:
            stub["headers"] = dict(self._headers)
        if self._body_contains:
            stub["bodyContains"] = list(self._body_contains)
        if match:
            stub["match"] = match
        if self._once:
            stub["once"] = True
        if self._record_response is not None:
            stub["recordResponse"] = self._record_response
        if priority != 0:
            stub["priority"] = priority
        return self._admin.register({**stub, "respond": {**respond, **fields}})


class JsonRpcStub(Stub):
    """A `POST` stub matching a JSON-RPC method."""

    def __init__(self, admin: StubAdmin, path: str) -> None:
        super().__init__(admin, "POST", path)

    def method(self, name: str) -> Self:
        return self.match_equals("/method", name)


class HttpStub(Stub):
    """A stub for any HTTP method and path, created by `client.stub(method, path)`."""

    def reply_text(
        self,
        body: str = "",
        *,
        status: int = 200,
        content_type: str = "text/plain",
        headers: Mapping[str, str] | None = None,
    ) -> RegisteredStub:
        _require_body_status(status)
        return self._reply_raw(status, body, content_type, headers)

    def reply_json(
        self, value: JsonValue, *, status: int = 200, headers: Mapping[str, str] | None = None
    ) -> RegisteredStub:
        """Replies with `value` as JSON; raises `ValueError` for NaN or infinity."""
        _require_body_status(status)
        return self._reply_raw(status, json.dumps(value, allow_nan=False), "application/json", headers)

    def reply_status(self, status: int) -> RegisteredStub:
        """Replies with `status` and an empty body."""
        if not 200 <= status <= 599:
            raise ValueError(f"status must be 200-599, got {status}")
        return self._reply_raw(status, "", "text/plain", None)

    def _reply_raw(
        self, status: int, body: str, content_type: str, headers: Mapping[str, str] | None
    ) -> RegisteredStub:
        fields = raw_fields(status, body, content_type)
        if headers:
            fields["headers"] = dict(headers)
        return self._reply("raw", fields)


def _require_body_status(status: int) -> None:
    if not 200 <= status <= 599 or status in _NO_BODY_STATUSES:
        raise ValueError(f"status {status} cannot carry a body: use 200-599 except 204, 205 and 304")
