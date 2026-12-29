# Generated from rust/crates/mokksy-client/openapi.yaml by scripts/generate_models.py (datamodel-code-generator 0.114.0). DO NOT EDIT.

from __future__ import annotations

from dataclasses import dataclass
from enum import StrEnum
from typing import Any


@dataclass(frozen=True, kw_only=True)
class StubInfo:
    """
    A registered stub and how often it matched.
    """

    id: str
    """
    Stub id.
    """
    path: str
    """
    The path or path pattern the stub matches.
    """
    match_count: int
    """
    Requests this stub served since the journal was last cleared.
    """
    name: str | None = None
    """
    The label given at registration.
    """
    method: str | None = None
    """
    HTTP method the stub requires; absent or null when it matches any.
    """


@dataclass(frozen=True, kw_only=True)
class FieldInfo:
    """
    A field that a kind reads from `respond`.
    """

    name: str
    """
    Field name in `respond`.
    """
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
    """
    An open connection of a `live` or `websocket` stub.
    """

    id: str
    """
    Stream id to send commands to.
    """
    path: str
    """
    Request path that opened the stream.
    """
    stub_id: str | None = None
    """
    The stub that opened the stream.
    """
    kind: str | None = None
    """
    `websocket` for a WebSocket; absent for an HTTP stream.
    """


class Action(StrEnum):
    """
    `chunk` and `error` send a frame (an SSE `error` event by default for `error`); `close` ends the body cleanly; `abort` drops the connection mid-body. `close` and `abort` take no `data`, `dataBase64` or `event`. A WebSocket takes only `chunk` (`data` as a text frame, `dataBase64` as a binary one, no `event`), `close` and `abort`.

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
    `chunk` and `error` send a frame (an SSE `error` event by default for `error`); `close` ends the body cleanly; `abort` drops the connection mid-body. `close` and `abort` take no `data`, `dataBase64` or `event`. A WebSocket takes only `chunk` (`data` as a text frame, `dataBase64` as a binary one, no `event`), `close` and `abort`.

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
    code: int | None = None
    """
    Close code of a WebSocket `close`: 1000-1003, 1007-1014 or 3000-4999.
    """
    reason: str | None = None
    """
    Close reason of a WebSocket `close`, at most 123 bytes; the code defaults to 1000.
    """


class Action1(StrEnum):
    webhook = 'webhook'


@dataclass(frozen=True, kw_only=True)
class Webhook:
    """
    One outgoing HTTP request, given up after 10 s. Only loopback hosts and those in `MOKKSY_WEBHOOK_HOSTS` (`*` allows all) are accepted, only over `http`; redirects and proxies are not used. At most 1000 webhooks are pending at a time.

    """

    action: Action1
    url: str
    """
    Where to send, an `http` URL.
    """
    method: str | None = None
    """
    HTTP method; `POST` when left out.
    """
    headers: dict[str, str] | None = None
    """
    Request headers; `content-type` is `application/json` unless given. `content-length` and `transfer-encoding` are refused.
    """
    data: Any | None = None
    """
    Body; a string is sent as is, anything else as compact JSON, and `null` counts as absent. Mutually exclusive with `dataBase64`.

    """
    data_base64: str | None = None
    """
    Body as standard base64, sent as the decoded bytes. Mutually exclusive with `data`.
    """
    delay_ms: int | None = None
    """
    Milliseconds to wait after the reply's `delayMs`.
    """


@dataclass(frozen=True, kw_only=True)
class Matcher:
    """
    `path` selects the target. Empty or starting with `/`: the parsed body, as a JSON pointer extended with `*` (any array element), `[key=value]` (array elements whose `key` equals `value`), `**` (the value and all its descendants) and `{a,b}` (the object keys `a` and `b`). `header:<name>` (name case-insensitive), `query:<name>` (every value of the parameter), `cookie:<name>`, `path` and `method`: the matching part of the request, as strings; an absent header, parameter or cookie has no values. `text`: the exact raw body, whose `matches` runs on bytes. Equality comparisons on `method` ignore ASCII case. At least one of `equals`, `equalsOrMissing`, `contains`, `matches` or `near` is required; `equalsOrMissing` cannot be combined with another of them.

    """

    path: str
    """
    The target to test; see the description of this schema.
    """
    equals: Any | None = None
    """
    The target must equal this JSON value.
    """
    equals_or_missing: Any | None = None
    """
    Matches the given non-null value or a path that resolves to no values.
    """
    contains: str | None = None
    """
    The target, or any value inside it when it is an object or array, must contain this text; numbers and booleans are compared as text.
    """
    matches: str | None = None
    """
    A regular expression that must match the whole string value.
    """
    near: float | None = None
    """
    The target number must be within `epsilon` of this value.
    """
    epsilon: float | None = None
    """
    Tolerance of `near`.
    """


@dataclass(frozen=True, kw_only=True)
class Respond:
    """
    `kind` selects a registered encoder; the other fields are encoder-specific. The bundled encoders reject unknown fields and fields of the wrong type. `raw`, `sse`, `stream` and `live` accept `status` (default 200). `websocket` upgrades the connection (`426` otherwise) and plays its `open` steps. `websocketMessage` matches the messages of such a connection (the handshake with the message as body), never HTTP requests, and plays its `steps` in reply. `GET /__mokksy/kinds` lists every kind and its fields.

    """

    kind: str
    """
    Name of the encoder that builds the reply, for example `raw`, `sse` or `openai.chat`.
    """
    delay_ms: int | None = None
    """
    Milliseconds to wait before a buffered response, or before the first body data of a streamed one.
    """
    chunk_delay_ms: int | None = None
    """
    Milliseconds to wait between the chunks of a streamed reply.
    """
    headers: dict[str, str] | None = None
    """
    Extra response headers; `content-type` replaces the default one.
    """


@dataclass(frozen=True, kw_only=True)
class StubCreated:
    """
    Reply to a successful registration.
    """

    id: str
    """
    The stub id, generated when the stub had none.
    """


@dataclass(frozen=True, kw_only=True)
class Error:
    """
    Why the server rejected the call.
    """

    error: str
    """
    Human-readable reason.
    """


@dataclass(frozen=True, kw_only=True)
class ClosestStub:
    """
    For an unmatched request, the stub that met the most conditions without matching. Absent if no stub met any, or the request was rejected before matching.

    """

    id: str
    """
    Stub id.
    """
    failed: list[str]
    """
    The conditions the stub did not meet.
    """
    name: str | None = None
    """
    The label of that stub.
    """


class Type(StrEnum):
    """
    Only events of this type.
    """

    request = 'request'
    webhook = 'webhook'
    webhook_reply = 'webhookReply'
    open = 'open'
    received = 'received'
    sent = 'sent'
    close = 'close'


@dataclass(frozen=True, kw_only=True)
class EventQuery:
    """
    Every given condition must hold; an empty query selects every event.
    """

    type: Type | None = None
    """
    Only events of this type.
    """
    path: str | None = None
    """
    The exact request path, without the scope prefix.
    """
    stub: str | None = None
    """
    The id of the stub that served the request or message, or sent the webhook or reply.
    """
    stream: str | None = None
    """
    Only events of the WebSocket with this id.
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
    """
    Body and request matchers that the request of the event must all meet.
    """


class BodyDropped(StrEnum):
    """
    Why the body was not kept; `tooLarge` for a body over the size limit, answered with `413`.
    """

    too_large = 'tooLarge'


@dataclass(frozen=True, kw_only=True)
class JournalEntry:
    """
    One mock request as the server received it, or one step of a webhook delivery: `webhook`, the request about to be sent, and `webhookReply`, the same request with `status` or `error`. Or one event of a WebSocket, `open`, `received`, `sent` or `close`, with the handshake request and the connection id in `stream`; the body of `received` and `sent` is the message. `sent` is recorded once the write succeeds (handed to the socket, not necessarily read), so a client may get a message just before the event is visible, and the `received` event of its answer may come first; await `sent`.
    """

    method: str
    """
    HTTP method.
    """
    path: str
    """
    Request path without the scope prefix.
    """
    received_at_ms: int
    """
    When the request was received, in milliseconds since the Unix epoch.
    """
    headers: dict[str, str]
    """
    Request headers.
    """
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
    What happened: `request`, `webhook`, `webhookReply`, `open`, `received`, `sent` or `close`. `/requests` and `/unmatched` only list requests; with `stub`, also `received` messages.

    """
    query: str | None = None
    """
    The raw query string.
    """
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
    """
    Id of the stub that served the request or message, or sent the webhook or reply; null or absent when none did.
    """
    scope: str | None = None
    """
    Scope of the request; null or absent outside a scope.
    """
    closest_stub: ClosestStub | None = None
    status: int | None = None
    """
    The status a `webhookReply` got back.
    """
    error: str | None = None
    """
    Why a `webhookReply` got no status.
    """
    stream: str | None = None
    """
    Id of the WebSocket of an `open`, `received`, `sent` or `close` event.
    """
    code: int | None = None
    """
    Close code of a `close` event, if there was one.
    """
    reason: str | None = None
    """
    Close reason of a `close` event, if there was one.
    """
    binary: bool | None = None
    """
    Whether the frame of a `received` or `sent` event was binary rather than text; absent on other entries.
    """


@dataclass(frozen=True, kw_only=True)
class KindInfo:
    """
    A `respond.kind` this server accepts.
    """

    kind: str
    """
    The value to put in `respond.kind`.
    """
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
    """
    What to match and how to reply. A request must meet every condition given.
    """

    path: str
    """
    Request path without the scope prefix; exact unless `pathIsRegex` is true.
    """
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
    Human-readable label; a non-blank name must be unique among the stubs of its scope.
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
    then: list[Webhook] | None = None
    """
    Webhooks the server sends for each request the stub serves, whether or not the client waits for the reply.
    """
