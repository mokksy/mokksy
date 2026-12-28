# Generated from rust/crates/mokksy-client/openapi.yaml by scripts/generate_models.py (datamodel-code-generator 0.114.0). DO NOT EDIT.

from __future__ import annotations

from dataclasses import dataclass
from enum import StrEnum
from typing import Any


@dataclass(frozen=True, kw_only=True)
class StubInfo:
    id: str
    path: str
    match_count: int
    name: str | None = None
    method: str | None = None


@dataclass(frozen=True, kw_only=True)
class FieldInfo:
    name: str
    type: str
    """
    JSON type of the value. Clients should treat a type they do not know as `any`.
    """
    default: Any | None = None
    """
    Value the kind uses when the stub leaves the field out; absent when there is no fixed default, for example the OpenAI and Anthropic `finishReason`, which depends on whether `toolCalls` is set.

    """


@dataclass(frozen=True, kw_only=True)
class StreamInfo:
    id: str
    path: str
    """
    Request path that opened the stream.
    """
    stub_id: str | None = None


class Action(StrEnum):
    """
    `chunk` and `error` send a frame (an SSE `error` event by default for `error`); `close` ends the body cleanly; `abort` drops the connection mid-body. `close` and `abort` take no `data`, `dataBase64` or `event`.

    """

    chunk = 'chunk'
    error = 'error'
    close = 'close'
    abort = 'abort'


@dataclass(frozen=True, kw_only=True)
class StreamCommand:
    """
    A live command; it has the shape of a `stream` step (`{action, data?, dataBase64?, event?, delayMs?}`) without `delayMs` and with `close`. Payloads are sent as given, including invalid UTF-8 and malformed JSON.

    """

    action: Action
    """
    `chunk` and `error` send a frame (an SSE `error` event by default for `error`); `close` ends the body cleanly; `abort` drops the connection mid-body. `close` and `abort` take no `data`, `dataBase64` or `event`.

    """
    data: Any | None = None
    """
    Frame payload; a string is sent as is, anything else (including `null`) as compact JSON. An absent payload is an empty frame. Mutually exclusive with `dataBase64`.

    """
    data_base64: str | None = None
    """
    Frame payload as standard base64, sent as the decoded bytes. Mutually exclusive with `data`.
    """
    event: str | None = None
    """
    SSE event name; must not contain a line break.
    """


@dataclass(frozen=True, kw_only=True)
class Matcher:
    """
    `path` selects the target. Empty or starting with `/`: the parsed body, as a JSON pointer extended with `*` (any array element), `[key=value]` (array elements whose `key` equals `value`), `**` (the value and all its descendants) and `{a,b}` (the object keys `a` and `b`). `header:<name>` (name case-insensitive), `query:<name>` (every value of the parameter), `cookie:<name>`, `path` and `method`: the matching part of the request, as strings; an absent header, parameter or cookie has no values. Equality comparisons on `method` ignore ASCII case. At least one of `equals`, `equalsOrMissing`, `contains`, `matches` or `near` is required.

    """

    path: str
    equals: Any | None = None
    equals_or_missing: Any | None = None
    """
    Matches the given non-null value or a path that resolves to no values.
    """
    contains: str | None = None
    matches: str | None = None
    """
    A regular expression that must match the whole string value.
    """
    near: float | None = None
    epsilon: float | None = None


@dataclass(frozen=True, kw_only=True)
class Respond:
    """
    `kind` selects a registered encoder; the other fields are encoder-specific. The bundled encoders reject unknown fields and fields of the wrong type. `raw`, `sse`, `stream` and `live` accept `status` (default 200). `GET /__mokksy/kinds` lists every kind and its fields.

    """

    kind: str
    delay_ms: int | None = None
    chunk_delay_ms: int | None = None
    headers: dict[str, str] | None = None
    """
    Extra response headers; `content-type` replaces the default one.
    """


@dataclass(frozen=True, kw_only=True)
class StubCreated:
    id: str


@dataclass(frozen=True, kw_only=True)
class Error:
    error: str


@dataclass(frozen=True, kw_only=True)
class ClosestStub:
    """
    For an unmatched request, the stub that met the most conditions without matching. Absent if no stub met any, or the request was rejected before matching.

    """

    id: str
    failed: list[str]
    """
    The conditions the stub did not meet.
    """
    name: str | None = None


class Type(StrEnum):
    request = 'request'


@dataclass(frozen=True, kw_only=True)
class EventQuery:
    """
    Every given condition must hold; an empty query selects every event.
    """

    type: Type | None = None
    path: str | None = None
    """
    The exact request path, without the scope prefix.
    """
    stub: str | None = None
    """
    The id of the stub that served the request.
    """
    after_seq: int | None = None
    """
    Only events with a higher `seq`.
    """
    limit: int | None = None
    """
    Return only the oldest this many; 0 returns none, leaving the count.
    """
    match: list[Matcher] | None = None


class BodyDropped(StrEnum):
    """
    Why the body was not kept; `tooLarge` for a body over the size limit, answered with `413`.
    """

    too_large = 'tooLarge'


@dataclass(frozen=True, kw_only=True)
class JournalEntry:
    method: str
    path: str
    received_at_ms: int
    """
    When the request was received, in milliseconds since the Unix epoch.
    """
    headers: dict[str, str]
    body: Any
    """
    The parsed value, including `{}` for an empty URL-encoded form. If parsing fails, the value is the original nonempty UTF-8 text or `null` for an empty or non-UTF-8 body.
    """
    seq: int | None = None
    """
    Grows strictly in the order entries are recorded, for the life of the server.
    """
    type: str | None = None
    """
    What happened; `request` is the only value today, and `/requests` and `/unmatched` only list requests.

    """
    query: str | None = None
    body_text: str | None = None
    """
    The exact body when it is UTF-8; left out for an empty body.
    """
    body_base64: str | None = None
    """
    The exact body, base64-encoded, when it is not UTF-8. Never both `bodyText` and `bodyBase64`.
    """
    body_dropped: BodyDropped | None = None
    """
    Why the body was not kept; `tooLarge` for a body over the size limit, answered with `413`.
    """
    matched_stub: str | None = None
    scope: str | None = None
    closest_stub: ClosestStub | None = None


@dataclass(frozen=True, kw_only=True)
class KindInfo:
    kind: str
    fields: list[FieldInfo]
    """
    The kind's own fields followed by the common ones (`delayMs`, `chunkDelayMs`, `headers`).
    """
    checked: bool
    """
    False when the kind accepts any fields (registered with `Registry::add`); `fields` then lists only the common ones.

    """


@dataclass(frozen=True, kw_only=True)
class Stub:
    path: str
    respond: Respond
    id: str | None = None
    """
    A nonempty ID, unique among registered stubs and stubs matched since the journal was last cleared.
    """
    method: str | None = None
    """
    HTTP method. Omit it to match any method.
    """
    name: str | None = None
    """
    Human-readable label, unique among registered stubs.
    """
    path_is_regex: bool | None = None
    """
    Treat `path` as a regular expression that must match the whole request path.
    """
    headers: dict[str, str] | None = None
    """
    Required request headers (case-insensitive name, exact value).
    """
    query: dict[str, str] | None = None
    """
    Required query parameters (exact value).
    """
    cookies: dict[str, str] | None = None
    """
    Required cookies (exact value).
    """
    cookie_patterns: dict[str, str] | None = None
    """
    Required cookies whose whole value matches a regular expression.
    """
    absent_cookies: list[str] | None = None
    """
    Cookies the request must not send.
    """
    body_contains: list[str] | None = None
    """
    Substrings of the raw request body; all must be present.
    """
    priority: int | None = None
    """
    Breaks ties between equally specific stubs; higher wins.
    """
    match: list[Matcher] | None = None
    """
    Body matchers; all must hold.
    """
    once: bool | None = None
    """
    Serve exactly one request, then remove the stub.
    """
