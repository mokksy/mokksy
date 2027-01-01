# Generated from rust/crates/mokksy-client/openapi.yaml by scripts/generate_models.py (datamodel-code-generator 0.114.0). DO NOT EDIT.

from __future__ import annotations

from dataclasses import dataclass
from enum import StrEnum
from typing import Any, Literal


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
    A field that a kind reads from `reply`.
    """

    name: str
    """
    Field name in `reply`.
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
    `send` and `error` send a frame (an SSE `error` event by default for `error`); `close` ends the body cleanly; `abort` drops the connection mid-body. `raw` writes its payload without framing, on HTTP streams only; `comment` writes SSE comment lines. `raw` and `comment` take only the payload; `close` and `abort` take no `data`, `dataBase64`, `event`, `id` or `retryMs`. A WebSocket takes only `send` (`data` as a text frame, `dataBase64` as a binary one, no `event`), `close` and `abort`.

    """

    send = 'send'
    error = 'error'
    comment = 'comment'
    raw = 'raw'
    close = 'close'
    abort = 'abort'


@dataclass(frozen=True, kw_only=True)
class StreamCommand:
    """
    A live command; it has the shape of a `stream` or `sse` step without `delayMs` and with `close`. Payloads are sent as given, including invalid UTF-8 and malformed JSON.

    """

    action: Action
    """
    `send` and `error` send a frame (an SSE `error` event by default for `error`); `close` ends the body cleanly; `abort` drops the connection mid-body. `raw` writes its payload without framing, on HTTP streams only; `comment` writes SSE comment lines. `raw` and `comment` take only the payload; `close` and `abort` take no `data`, `dataBase64`, `event`, `id` or `retryMs`. A WebSocket takes only `send` (`data` as a text frame, `dataBase64` as a binary one, no `event`), `close` and `abort`.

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
    id: str | None = None
    """
    SSE `id` field, only on an SSE stream; must not contain a line break. Empty resets the last ID.
    """
    retry_ms: int | None = None
    """
    SSE `retry` field, only on an SSE stream.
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
    send = 'send'
    error = 'error'
    raw = 'raw'
    abort = 'abort'


@dataclass(frozen=True, kw_only=True)
class StreamStep:
    """
    A step of a `stream` reply. `send` and `error` write `data` or `dataBase64` in the stream's framing, `raw` writes it without framing, and `abort` drops the connection.
    """

    action: Action1
    data: Any | None = None
    """
    A string is sent as is, anything else (including `null`) as compact JSON.
    """
    data_base64: str | None = None
    """
    Payload as standard base64. Mutually exclusive with `data`.
    """
    event: str | None = None
    """
    Accepted only as `null`; a `stream` has no SSE fields.
    """
    id: str | None = None
    """
    Accepted only as `null`; a `stream` has no SSE fields.
    """
    retry_ms: int | None = None
    """
    Accepted only as `null`; a `stream` has no SSE fields.
    """
    delay_ms: int | None = None
    """
    Milliseconds to wait before this step.
    """


class Action2(StrEnum):
    send = 'send'
    error = 'error'
    comment = 'comment'
    raw = 'raw'
    abort = 'abort'


@dataclass(frozen=True, kw_only=True)
class SseStep:
    """
    A step of an `sse` reply. `send` and `error` write one event (`error` names it `error` by default), `comment` writes `: ` lines, `raw` writes its payload as is, to break the protocol, and `abort` drops the connection.
    """

    action: Action2
    data: Any | None = None
    """
    A string is sent as is, anything else (including `null`) as compact JSON.
    """
    data_base64: str | None = None
    """
    Payload as standard base64. Mutually exclusive with `data`.
    """
    event: str | None = None
    id: str | None = None
    """
    Empty resets the client's last ID.
    """
    retry_ms: int | None = None
    delay_ms: int | None = None
    """
    Milliseconds to wait before this step.
    """


class Kind(StrEnum):
    stream = 'stream'


class Framing(StrEnum):
    ndjson = 'ndjson'
    raw = 'raw'


@dataclass(frozen=True, kw_only=True)
class StreamReply:
    """
    The reply of kind `stream`. Kind `live` takes the same fields without `steps`.
    """

    kind: Kind
    steps: list[StreamStep]
    framing: Framing | None = Framing.raw
    content_type: str | None = None
    """
    Overrides the framing's content type.
    """
    status: int | None = None


class Kind1(StrEnum):
    sse = 'sse'


@dataclass(frozen=True, kw_only=True)
class SseReply:
    """
    The reply of kind `sse`: server-sent events. Kind `sse.live` takes the same fields without `steps` and is fed by live commands.
    """

    kind: Kind1
    steps: list[SseStep]
    content_type: str | None = None
    """
    Overrides `text/event-stream`.
    """
    status: int | None = None


class Action3(StrEnum):
    webhook = 'webhook'


@dataclass(frozen=True, kw_only=True)
class Webhook:
    """
    One outgoing HTTP request, given up after 10 s. Only loopback hosts and those in `MOKKSY_WEBHOOK_HOSTS` (`*` allows all) are accepted, only over `http`; redirects and proxies are not used. At most 1000 webhooks are pending at a time.

    """

    action: Action3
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
class Match:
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
class Reply:
    """
    `kind` selects a registered encoder; the other fields are encoder-specific. The bundled encoders reject unknown fields and fields of the wrong type. `raw`, `stream`, `live`, `sse` and `sse.live` accept `status` (default 200). `websocket` upgrades the connection (`426` otherwise) and plays its `open` steps. `websocketMessage` matches the messages of such a connection (the handshake with the message as body), never HTTP requests, and plays its `steps` in reply. `GET /__mokksy/kinds` lists every kind and its fields. `StreamReply` and `SseReply` describe the streams.

    """

    kind: str
    """
    Name of the encoder that builds the reply, for example `raw`, `stream` or `openai.chat`.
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
    response = 'response'
    chunk = 'chunk'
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
    Only events of the WebSocket or streamed reply with this id.
    """
    exchange: int | None = None
    """
    Only events of the exchange that the entry with this `seq` began.
    """
    status: int | None = None
    """
    Only `response` and `webhookReply` events with this status.
    """
    after_seq: int | None = None
    """
    Only events with a higher `seq`.
    """
    limit: int | None = None
    """
    Return only the oldest this many; 0 returns none, leaving the count.
    """
    match: list[Match] | None = None
    """
    Body and request matchers that the request of the event must all meet.
    """


@dataclass(frozen=True, kw_only=True)
class EventBase:
    seq: int
    """
    Grows strictly in the order entries are recorded, for the life of the server.
    """
    exchange: int
    """
    The `seq` of the entry that began the exchange: a `request` and a `webhook` carry their own; WebSocket events carry that of their handshake, a `response`, `chunk` or `close` that of its request, and a `webhookReply` that of its `webhook`.
    """
    method: str
    """
    HTTP method.
    """
    path: str
    """
    Request path without the scope prefix.
    """
    timestamp_ms: int
    """
    When the entry was recorded, in milliseconds since the Unix epoch.
    """
    headers: dict[str, str]
    """
    Request headers.
    """
    body: Any
    """
    The parsed value, including `{}` for an empty URL-encoded form. If parsing fails, the value is the original nonempty UTF-8 text or `null` for an empty or non-UTF-8 body.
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
    matched_stub: str | None = None
    """
    Id of the stub that served the request or message, or sent the webhook or reply; null or absent when none did.
    """
    scope: str | None = None
    """
    Scope of the request; null or absent outside a scope.
    """


class Type1(StrEnum):
    request = 'request'
    webhook = 'webhook'


class BodyDropped(StrEnum):
    """
    Why the body was not kept; `tooLarge` for a body over the size limit, answered with `413`.
    """

    too_large = 'tooLarge'


@dataclass(frozen=True, kw_only=True)
class RequestEvent(EventBase):
    """
    `request`, a mock request as the server received it, or `webhook`, the request about to be sent.
    """

    type: Literal['request', 'webhook']
    body_dropped: BodyDropped | None = None
    """
    Why the body was not kept; `tooLarge` for a body over the size limit, answered with `413`.
    """
    closest_stub: ClosestStub | None = None


class Type2(StrEnum):
    webhook_reply = 'webhookReply'


@dataclass(frozen=True, kw_only=True)
class WebhookReplyEvent(EventBase):
    """
    What a webhook got back: the outgoing request again, with `status` or `error`.
    """

    type: Literal['webhookReply']
    status: int | None = None
    """
    The status the webhook got back.
    """
    error: str | None = None
    """
    Why the webhook got no status.
    """


class Type3(StrEnum):
    received = 'received'
    sent = 'sent'


@dataclass(frozen=True, kw_only=True)
class MessageEvent(EventBase):
    """
    A WebSocket message, `received` or `sent`, with the handshake request; the body is the message. `sent` is recorded once the write succeeds (handed to the socket, not necessarily read), so a client may get a message just before the event is visible, and the `received` event of its answer may come first; await `sent`.
    """

    type: Literal['received', 'sent']
    stream: str
    """
    Id of the WebSocket.
    """
    binary: bool
    """
    Whether the frame was binary rather than text.
    """
    closest_stub: ClosestStub | None = None


class Type4(StrEnum):
    response = 'response'


class BodyDropped1(StrEnum):
    """
    Why the body of a buffered reply was not kept.
    """

    not_recorded = 'notRecorded'
    too_large = 'tooLarge'


@dataclass(frozen=True, kw_only=True)
class ResponseEvent(EventBase):
    """
    The reply handed to the HTTP library, which does not prove the client got it. `headers` is empty and `body` is the reply's, kept only when the stub's `recordResponse` or `MOKKSY_JOURNAL_RESPONSES` asks for it; a streamed reply has a `stream` id and no body of its own.
    """

    type: Literal['response']
    status: int
    """
    The status of the reply.
    """
    stream: str | None = None
    """
    Id of a streamed reply.
    """
    body_dropped: BodyDropped1 | None = None
    """
    Why the body of a buffered reply was not kept.
    """


class Type5(StrEnum):
    chunk = 'chunk'


class BodyDropped2(StrEnum):
    """
    Why the payload was not kept.
    """

    too_large = 'tooLarge'


@dataclass(frozen=True, kw_only=True)
class ChunkEvent(EventBase):
    """
    One frame of a streamed reply, recorded only when bodies are; `body` is the payload without its framing.
    """

    type: Literal['chunk']
    stream: str
    """
    Id of the streamed reply.
    """
    event: str | None = None
    """
    The SSE event name.
    """
    body_dropped: BodyDropped2 | None = None
    """
    Why the payload was not kept.
    """


class Type6(StrEnum):
    open = 'open'
    close = 'close'


@dataclass(frozen=True, kw_only=True)
class ConnectionEvent(EventBase):
    """
    A WebSocket that opened or closed, with the handshake request, or the end of a streamed HTTP reply (`close`, with empty `headers`).
    """

    type: Literal['open', 'close']
    stream: str
    """
    Id of the WebSocket or streamed reply.
    """
    aborted: bool | None = None
    """
    On `close`: whether the connection ended without a close frame from either side, or the streamed reply did not complete.
    """
    code: int | None = None
    """
    Close code of a `close` event, if there was one.
    """
    reason: str | None = None
    """
    Close reason of a `close` event, if there was one.
    """


@dataclass(frozen=True, kw_only=True)
class KindInfo:
    """
    A `reply.kind` this server accepts.
    """

    kind: str
    """
    The value to put in `reply.kind`.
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
    reply: Reply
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
    Breaks ties between equally specific stubs; higher wins. At an equal priority too, a `once` stub wins a full tie against one that is not `once`.
    """
    match: list[Match] | None = None
    """
    Body matchers; all must hold.
    """
    once: bool | None = None
    """
    Serve exactly one request, then remove the stub. Wins a full tie against a stub that is not `once`.
    """
    record_response: bool | None = None
    """
    Whether to journal the reply's body and stream chunks; unset follows `MOKKSY_JOURNAL_RESPONSES`.
    """
    then: list[Webhook] | None = None
    """
    Webhooks the server sends for each request the stub serves, whether or not the client waits for the reply.
    """


type Event = RequestEvent | WebhookReplyEvent | MessageEvent | ConnectionEvent | ResponseEvent | ChunkEvent
"""
One entry of the journal; `type` says which variant it is. All variants share the fields of `EventBase`.
"""
