# Mokksy server

Requirements for the `mokksy` binary (`rust/`). Written from the implementation as of 2026-12-10.
The admin API schema is [`openapi.yaml`](../rust/crates/mokksy-client/openapi.yaml).

## Startup

- **SRV-1** MUST — Listen on `127.0.0.1:4242` by default; `--host` and `--port` override it, and port `0` picks a free port.
- **SRV-137** MUST — Serve HTTP/1.1 and cleartext HTTP/2 (prior knowledge) on the same port.
- **SRV-2** MUST — Print `MOKKSY_LISTENING http://<host>:<port>` to stdout once the port is bound.
- **SRV-3** MUST — Exit with code 1 and a message on stderr when the port cannot be bound.
- **SRV-4** MUST — With `--exit-on-stdin-eof`, exit when stdin closes.
- **SRV-5** MUST — With `--version`, print `mokksy <version>` and exit without listening.
- **SRV-6** MUST — Limit request bodies, stub registrations included, to 2 MiB, or to `MOKKSY_MAX_BODY_BYTES` when set, and answer a larger one with `413`.
- **SRV-7** MUST — Exit with code 1 when `MOKKSY_MAX_BODY_BYTES` is not a number of bytes.
- **SRV-8** MUST — Exit with code 1 and a usage message on stderr for an unknown flag, or for `--port`, `--host` or `--config` without a value.
- **SRV-153** MAY — Let a binary built on the `mokksy` crate mount its own routes (e.g. a WebSocket handler) on the router of the normal CLI, `--config` included, with `cli::run_with`; the admin API, the stub fallback and the body limit stay unchanged; the limit also bounds extractor-read bodies of the new routes, not WebSocket frames. No endpoint is added by default.
- ~~**SRV-9** SHOULD — With `--quiet`, do not log requests and responses on stderr.~~ Retired: merged into SRV-120.

## Config file

- **SRV-10** MUST — Register the stubs of the YAML file named by `--config`, or else by `MOKKSY_CONFIG`, before the port is bound; YAML merge keys (`<<`) apply, and an empty `stubs:` registers nothing.
- **SRV-11** MUST — Fail to start when the `--config` file cannot be read.
- **SRV-12** MUST — Warn and start without stubs when the `MOKKSY_CONFIG` file does not exist.
- **SRV-13** MUST — Fail to start on the first invalid stub in the file, naming it; a file that repeats a mapping key is invalid.
- ~~**SRV-14** MUST — For a legacy entry, reject a `sse` or `stream` response that has no chunks or sets a `status` other than 200.~~ Retired: the legacy `response` config format was removed.
- ~~**SRV-15** MUST — Default a legacy config entry's method to `GET`; an admin-format entry follows `Stub` (no method matches any).~~ Retired: the legacy `response` config format was removed.
- **SRV-16** MUST — Accept in the file's `stubs` list only stubs in the admin API `Stub` format (each has `reply`); fail to start on an entry without `reply`, including one in the removed legacy `response` format.

## Stub registration

- **SRV-20** MUST — Answer `POST /__mokksy/stubs` with `201` and the stub `id`.
- **SRV-21** MUST — Generate an `id` that is not in use when the stub has none.
- **SRV-22** MUST — Reject an empty `id`, or one used by a registered stub, by a match since the request journal was cleared, even if its entry was dropped (SRV-150), or named by a retained event other than a reply (`response`, `chunk`, `close`), or held by an open stream or WebSocket.
- **SRV-23** MUST — Reject a non-blank `name` already used by a stub in the same scope.
- **SRV-24** MUST — Answer `400` with an `error` message for a malformed stub or an unknown top-level field.
- **SRV-25** MUST — Reject an unknown `reply.kind`.
- **SRV-26** MUST — Reject a `reply` field that its `kind` does not use, has the wrong type, or is required and missing. Check the common fields on every kind: `delayMs` and `chunkDelayMs` are non-negative integers, `headers` is an object.
- **SRV-27** MUST — Reject a matcher whose non-empty `path` neither starts with `/` nor names a target of SRV-138 (with a non-empty name for `header:`, `query:` and `cookie:`).
- **SRV-28** MUST — Reject a matcher that has none of `equals`, `equalsOrMissing`, `contains`, `matches` and `near`. When used, `equalsOrMissing` must be the only condition.
- **SRV-29** MUST — Reject an invalid regular expression, a response status outside 200-599, content type or response header at registration, and an SSE `event` name that is not a string or holds a line break.
- ~~**SRV-30** MUST — Answer `413` to a stub larger than the body limit (SRV-6).~~ Retired: merged into SRV-6.

- **SRV-185** MUST — Read `reply` in a stub and the action `send` in steps and live commands, with no aliases: answer `400` naming the field to a stub with `respond` and to a step or live command with the action `chunk` (on the WebSocket, an SRV-114 `error` message), and name the schemas `Reply` (was `Respond`) and `Match` (was `Matcher`) in the OpenAPI document; the stub field `match` keeps its name.

## Matching

- **SRV-40** MUST — Match a stub only when all of its conditions hold.
- **SRV-41** MUST — Match `path` exactly, or as a regular expression over the whole path when `pathIsRegex` is true.
- **SRV-42** MUST — Compare `method` and header names without regard to case, and header values exactly.
- **SRV-136** MUST — Combine repeated request headers in arrival order with `, ` (`; ` for `cookie`) and keep non-UTF-8 header values lossily, for matching and the journal alike.
- **SRV-43** MUST — Match each `query` and `cookies` entry by exact value.
- **SRV-44** MUST — Match each `cookiePatterns` entry as a regular expression over the whole cookie value.
- **SRV-45** MUST — Fail a stub when the request sends a cookie listed in `absentCookies`.
- **SRV-46** MUST — Require every `bodyContains` string to occur in the raw body.
- **SRV-47** MUST — Resolve a matcher `path` as slash-separated object keys and zero-based array indices where `*` selects every array element and `[key=value]` selects elements whose string `key` equals `value`. `**` selects the current value and all its descendants, and `{a,b}` selects the object keys `a` and `b`; braces without a comma are a literal key. An empty path is the whole body.
- **SRV-48** MUST — Hold a matcher when any value its path selects satisfies it.
- **SRV-49** MUST — Compare `equals` and `equalsOrMissing` numbers by numeric value. `equalsOrMissing` also matches when the path is absent.
- **SRV-50** MUST — Apply `contains` to any string or scalar leaf under the selected value.
- **SRV-51** MUST — Accept a number for `near` within `epsilon`, default `1e-6`.
- **SRV-52** MUST — Match URL-encoded and multipart bodies by field name; a repeated name becomes an array, and a file part exposes `filename`, `contentType`, `text` and `size`.
- **SRV-138** MUST — Select a matcher's target by its `path`: `header:<name>` (name without regard to case), `query:<name>` (every value of the parameter), `cookie:<name>`, `path`, `method` or `text` address that part of the request as strings (`text` is the exact request body; its `matches` runs on bytes), and an absent header, parameter or cookie has no values; an empty path or one starting with `/` addresses the body.
- **SRV-139** MUST — Hold a `matches` matcher when a selected string value matches its regular expression over the whole value; a non-string value does not.

## Stub selection

- **SRV-60** MUST — Among matching stubs, prefer in order: the request's scope over shared, more conditions, higher `priority` (default 0), an exact path over a regex path (`pathIsRegex`), a `once` stub (SRV-186), earlier registration.
- **SRV-61** MUST — Serve a `once` stub to exactly one request, also under concurrency, then remove it.
- **SRV-62** SHOULD — Log a warning when only registration order decided between stubs that are not `once`.
- **SRV-63** MUST — Answer `404` when no stub matches.
- **SRV-64** SHOULD — When at least one condition matched, identify a closest eligible stub by ID, optional name and failed conditions.
- **SRV-65** MUST — Keep another scope's stubs out of the `404` explanation.
- **SRV-66** MUST — Keep expected header values out of the `404` response and the log.

- **SRV-186** MUST — Among matching stubs that tie on scope, number of conditions, `priority` and path exactness, prefer a `once` stub over one that is not, before registration order.

## Responses

- **SRV-70** MUST — Wait `delayMs` before returning a buffered response or emitting the first streamed body data.
- **SRV-71** MUST — Wait `chunkDelayMs` between the chunks of a streamed response, except on `live` streams.
- **SRV-72** MUST — Add `reply.headers` to the response; `content-type` replaces the default.
- **SRV-73** MUST — For `raw`, return `status` (default 200), `body` or the bytes of `bodyBase64` (SRV-147), and `contentType` (default `application/json`, or `application/octet-stream` with `bodyBase64`).
- **SRV-74** MUST — On an SSE stream (SRV-189), send each `send` step as a server-sent event, splitting multi-line data into several `data:` lines.
- **SRV-75** MUST — For `stream`, play `steps` (SRV-146) in order, each after its own `delayMs`, with `chunkDelayMs` (SRV-71) between steps: `send` sends a frame, `error` sends a frame and continues (on SSE, the default event name is `error`), `abort` drops the connection.
- **SRV-145** MUST — Let a test serve wrong data: `raw`, `stream` and `sse` send their status, body and steps as given, without checking them against any provider API, on any mock path including provider routes (`/__mokksy/*` stays the admin API), so a stub can answer with malformed JSON, wrong types, missing fields, broken frames or a dropped connection. Provider kinds build replies in their provider's wire format and send each value of the right JSON type (SRV-26) as given, even one the provider never sends, such as any `finishReason`, `model` or tool name.
- **SRV-76** MUST — Frame `stream` and `live` output as `raw` (the payload as is, the default) or `ndjson` (the payload followed by LF), with that framing's content type unless `contentType` overrides it (SRV-152). Answer `400` to `framing: sse`, naming the kinds `sse` and `sse.live`.
- **SRV-146** MUST — Give stream `steps` and live commands one shape, `{action, data?, dataBase64?, delayMs?}`, to which SRV-189 and SRV-190 add: `send` and `error` take an optional payload (`data` or `dataBase64`, not both) and, on SSE only, an optional `event` (default `error` for `error`); `abort` takes neither; `close` takes neither and, except on WebSockets (SRV-172), is a live command only; `delayMs` is a step field only. A string `data` is sent as is and any other JSON value, `null` included, as compact JSON; an absent payload is an empty frame. For HTTP, answer `400` and name the problem for any other key or combination, including the former step keys, such as `{"chunk": ...}`. WebSocket rejections follow SRV-114.
- **SRV-147** MUST — Send the decoded bytes of `dataBase64` (steps and live commands) and `bodyBase64` (`raw`) as they are. Reject invalid base64 or supplying both payload fields with HTTP `400` or the WebSocket error of SRV-114.
- **SRV-148** MUST — Accept arbitrary payload bytes under every framing, including invalid UTF-8, malformed JSON and NUL bytes. Apply framing without decoding or replacing payload bytes: `sse` splits the bytes into `data:` lines at CR, LF and CRLF. Scripted steps and live commands behave identically.
- **SRV-152** MUST — Accept `contentType` on `stream`, `live`, `sse` and `sse.live`, overriding the framing's content type, so `raw` steps can simulate a broken `text/event-stream`. Answer `400` to a value that is not a valid header value.
- **SRV-189** MUST — Stream server-sent events with the kinds `sse` (`steps`) and `sse.live`, which take `status` and `contentType` but no `framing`, and otherwise behave as `stream` and `live`, with `text/event-stream` as content type. On an SSE stream, `send` and `error` also take `event` (a string without a line break), `id` (a string without a line break, possibly empty) and `retryMs` (a non-negative integer), written as `event:`, `id:` and `retry:` lines in that order, and a `comment` step or live command writes each line of its payload as a `: ` line. Reject `event`, `id`, `retryMs` and `comment` with HTTP `400` or the WebSocket error of SRV-114 anywhere else. A comment is not journaled.
- **SRV-190** MUST — A `raw` step or live command of an HTTP stream writes its payload (`data` or `dataBase64`) without framing and takes no other field, so a test can break the protocol in the middle of a stream; the journal records it as a chunk without an event name. A WebSocket rejects it.
- **SRV-131** MUST — For `stream` and `live`, answer with `status` (default 200).
- **SRV-135** MUST — Give encoders the whole request: method, path, headers, query and parsed body.

Provider response formats are specified in [AI-Mocks](ai-mocks.md).

## Admin API

- **SRV-90** MUST — Answer `GET /__mokksy/health` with `200` and `ok`.
- **SRV-162** MUST — Answer `GET /__mokksy/openapi.yaml` with the admin API's OpenAPI document, byte for byte, as `application/yaml`.
- **SRV-91** MUST — List stubs in registration order with their `matchCount` since the journal was last cleared.
- **SRV-92** MUST — Remove one stub with `204`, or answer `404` when the ID is absent from the scopes selected by SRV-103.
- **SRV-93** MUST — On `DELETE /__mokksy/stubs`, remove stubs and keep the journal.
- **SRV-94** MUST — On `DELETE /__mokksy/requests`, clear the journal, webhook events included, and match counts and keep the stubs.
- **SRV-95** MUST — On `POST /__mokksy/reset`, remove stubs and journal entries, webhook events included.
- **SRV-96** MUST — Journal every mock request, matched or not, including one rejected with `413`. Entries record method, normalized path, receive time (`timestampMs`, SRV-179), headers, raw query, parsed body and the matched stub ID (if any).
- **SRV-149** MUST — Keep a journaled request body exactly, never decoded lossily: a UTF-8 body as `bodyText`, any other as `bodyBase64`, each left out for an empty body. `body` holds the parsed value, including `{}` for an empty URL-encoded form (SRV-52). When parsing fails, use the original nonempty UTF-8 text or `null` for an empty or non-UTF-8 body. A body that was not kept is marked `bodyDropped` (`tooLarge` for SRV-96's `413`). `bodyContains` (SRV-46) and the `text` target (SRV-138) read the exact bytes.
- **SRV-97** MUST — Filter `GET /__mokksy/requests` by `stub`, and return the number of entries in `x-mokksy-count`; with `stub`, the number of requests it served since the journal was cleared, dropped entries included.
- **SRV-150** MUST — Keep the journal within `MOKKSY_JOURNAL_MAX_ENTRIES` (default 200000) and `MOKKSY_JOURNAL_MAX_BYTES` (default 64 MiB or 16 times the SRV-6 limit, whichever is larger) by dropping the oldest entries in buckets of an eighth of a limit, never the newest bucket. Bytes are estimated per entry as a fixed overhead plus the request, its parsed or text copy and, for a miss, its closest stub. Match counts stay exact; they and the dropped count last until the journal of their scope is cleared. `GET /__mokksy/unmatched` reports how many unmatched requests of its scopes were dropped in `Mokksy-Journal-Dropped-Unmatched`; with `stub`, unmatched WebSocket messages are counted too. Startup fails for a limit that is not a positive number, or a byte limit under 16 times the SRV-6 limit.
- **SRV-160** MUST — Give each journal entry a `seq` that grows strictly in the order recorded and is never reused, clears included, and a `type` (`request`, `response`, `chunk` (SRV-184), `webhook`, `webhookReply`, `open`, `received`, `sent` or `close`); only `request` entries are requests: listed by `/requests` and `/unmatched` and counted (the `stub` filters add messages, SRV-176). A WebSocket handshake is an ordinary `request`; its connection then records `open` (once the upgrade completes, so a failed one records nothing but its `request`; a client may see the `101` a moment before it), `received` (before any reply), `sent` (once the write succeeds; a write that fails or is cut short records none) and `close` (with `code` and `reason`, if any), each with the handshake request, the scope and `stream`, the connection id. The body of `received` and `sent` is the message, and their `binary` says whether its frame was binary rather than text; other entries have no `binary`. `close` also has `aborted` (SRV-182). `sent` means handed to the socket, not read by the client, so a client may get a message a moment before its `sent` event is visible, and the `received` event of its answer may come first; await `sent` rather than query it once. `matchedStub` is the handshake stub, except on `received` (SRV-176) and on the `sent` events of a reply, where it is the message stub.
- **SRV-161** MUST — Answer `POST /__mokksy/events/query` with the entries of the SRV-103 scopes that meet every given condition (`type`, exact `path`, matched, served or sending `stub`, `stream`, `exchange` (SRV-178), `status` of a `response` or `webhookReply`, `afterSeq`, `match` as in SRV-138), in `seq` order, at most `limit` of them; `x-mokksy-count` gives how many met them and `Mokksy-Journal-Last-Seq` the newest `seq` recorded. `400` for an unknown field, value or invalid matcher, or `status` with a `type` that has none, `413` over the SRV-6 limit. `Mokksy-Journal-Dropped-Through` gives the highest `seq` dropped (SRV-150) from those scopes when it is after `afterSeq`.
- **SRV-98** MUST — List only requests that matched no stub on `GET /__mokksy/unmatched`.
- **SRV-142** MUST — Answer `GET /__mokksy/stubs/{id}` with the stub as listed by SRV-91 (including `matchCount`), or `404` when the ID is absent from the scopes selected by SRV-103, which includes a `once` stub that was consumed and a removed stub. A client counts matches that must survive removal with `GET /__mokksy/requests?stub={id}` (SRV-97).
- **SRV-143** MUST — Record on an unmatched journal entry `closestStub` (`id`, `name`, `failed`): the same stub the `404` reply names as closest; omit it when no stub met a condition or the request was rejected before matching (`413`). `GET /__mokksy/unmatched?stub={id}` returns only the unmatched entries whose `closestStub.id` is that ID, across the scopes the filter admits, and an unknown ID gives an empty list, not `404`. It lists only requests, and WebSocket messages (SRV-176), that matched no stub and whose closest stub was this one: a request that matched another stub, or came closer to another stub, is not listed. Journal history that names a stub as closest reserves its ID like SRV-96's matches.
- **SRV-144** MUST — Apply the `default:` of the OpenAPI document to every field a stub leaves out.
- **SRV-99** MUST — Answer an unknown `/__mokksy/*` URL with `404` without journaling it.
- **SRV-132** MUST — List every registered `reply` kind on `GET /__mokksy/kinds` with the name and JSON type of each field it reads, common fields included, and whether unknown fields are rejected; include in each field its `default` when the kind has a fixed one.

## Scopes

- **SRV-100** MUST — Treat a request to `/__scope/{id}/<path>` as a request for `<path>` in scope `{id}`.
- **SRV-101** MUST — Match a stub registered with `?scope={id}` only to requests of that scope.
- **SRV-102** MUST — Match a stub registered without a scope to requests of every scope.
- **SRV-103** MUST — With `?scope={id}`, limit listing, removal, clearing and reset to that scope; with `?unscoped=true`, to stubs, requests and streams without a scope.
- **SRV-188** MUST — Answer `400` with an `error`, and change nothing, when an admin call that SRV-103 filters has a query parameter other than `scope`, `unscoped`, `stub` or `path`, so that a mistyped filter does not widen the call to every scope.
- **SRV-133** MUST — Answer a request to `/__scope//<path>` (empty scope id) with `404` and an `Error` body, without journaling it.
- **SRV-134** MUST — Answer an admin call with an empty `?scope=`, or with both `scope` and `unscoped=true`, with `400` and an `Error` body.

## Live streams

- **SRV-110** MUST — Hold the connection of a `live` stub open and return its stream id in `x-mokksy-stream-id`.
- **SRV-111** MUST — List open streams on `GET /__mokksy/streams` in opening order, filtered by `scope` and `path`.
- **SRV-112** MUST — Accept the commands of SRV-146, SRV-189 and SRV-190 (`send`, `error`, `comment`, `raw`, `close` and `abort`) on `POST /__mokksy/streams/{id}/commands`, answering `204`; answer `400` to a malformed command or an `event` name that holds a line break, leaving the stream open.
- **SRV-113** MUST — Answer `404` to a command for a stream that is not open.
- **SRV-114** MUST — Accept the same commands as text messages on the WebSocket `/__mokksy/streams/{id}/ws`. On rejection, send a JSON text message with an `error` string describing the validation failure or stating that the stream is not open. A malformed command leaves an open stream usable.
- **SRV-116** MUST — Let at most 10000 live commands, with payloads of at most 16 times the SRV-6 limit in bytes, wait for one live stream or WebSocket, until its writer takes them. Refuse a command over either limit, with `429` on the SRV-112 endpoint and an SRV-114 `error` message on the WebSocket, closing nothing.
- **SRV-115** MUST — On `POST /__mokksy/reset` and `DELETE /__mokksy/stubs`, end the open live streams in the scopes selected by SRV-103; on `DELETE /__mokksy/stubs/{id}`, end that stub's streams.

## WebSockets

A `websocket` stub's `open` list holds the steps of SRV-146, played after the upgrade. A `websocketMessage` stub's `steps` list holds the same, played in reply to a message.

- **SRV-171** MUST — Match each text or binary message as a request (the handshake's method, path, headers, query and scope, the message as body) against message stubs only, ranked, consumed by `once` and prioritised like HTTP stubs. A message stub is one whose kind returns a WebSocket reply at registration, as `websocketMessage` does; HTTP requests never match it, nor name it as the closest stub. Play the winner's steps, with its `reply.delayMs` and `chunkDelayMs`, after the `open` steps and the scripts and live commands queued before it, and before any live command sent after its `received` event is visible, and send its `then` webhooks, timed from the match. A matched reply still plays after its stub is removed, and its events keep that stub id even if a new stub takes it. Close with `1011` if the winner's kind fails or returns no reply; answer `500` to an HTTP request whose kind returns one.
- **SRV-170** MUST — Accept the upgrade for a `websocket` stub, with `reply.headers` on the `101` and the connection id in `x-mokksy-stream-id`, then play `open`: `reply.delayMs` delays the first step and `chunkDelayMs` the ones between. Answer a request that is not an upgrade with `426`.
- **SRV-172** MUST — On a WebSocket, in `open`, `steps` and live commands alike, `send` sends `data` as a text frame and `dataBase64` as a binary one, `close` takes an optional `code` (default 1000 with a `reason`) and `reason` of at most 123 bytes, and `abort` drops the connection without a close frame. Reject `error`, `event` and codes that may not be sent.
- **SRV-173** MUST — List open WebSockets on `GET /__mokksy/streams` with `kind: websocket` and accept SRV-172 commands for them as SRV-112 and SRV-114 do. A command, `abort` included, takes effect after the script that is playing and the replies and commands queued before it (SRV-171).
- **SRV-174** MUST — Close a WebSocket with `1009` when it receives a message over the SRV-6 limit, and with `1008` when more than 32 replies wait to be played. A matched reply waits from the match until the writer takes it, one without steps included.
- **SRV-175** MUST — Close WebSockets with `1001` in the cases of SRV-115.
- **SRV-176** MUST — Name the matched stub on the `received` event and count the message in that stub's matches (`matchCount`, and `x-mokksy-count` of `GET /__mokksy/requests?stub=`, which lists its `received` entries). Record an unmatched message with the closest message stub, list it in `GET /__mokksy/unmatched?stub=` of that stub, and send nothing.
- **SRV-177** MUST — On `GET /__mokksy/unmatched/messages`, list the unmatched WebSocket messages of its scopes, only those closest to `stub` if given, and count the dropped unmatched messages in `Mokksy-Journal-Dropped-Unmatched`.

## Webhooks

A stub's `then` list holds steps `{action: "webhook", url, method?, headers?, data?, dataBase64?, delayMs?}`.

- **SRV-163** MUST — Send each `then` webhook once `reply.delayMs` plus its `delayMs` has passed, even if the client disconnected.
- **SRV-164** MUST — Send method (default `POST`), headers and exact body to `url`, giving up after 10 s; the body is the payload of SRV-146, with `data: null` counted as absent, and `content-type` defaults to `application/json`. Answer `400` to a `content-length` or `transfer-encoding` header.
- **SRV-166** MUST — Send only to loopback and `MOKKSY_WEBHOOK_HOSTS` (`*` = all), with no redirects or proxy; reject other hosts with `400`. `https` gets `400`.
- **SRV-167** MUST — Cancel pending webhooks on stub removal and scope reset; consuming a `once` stub cancels nothing. A cancelled webhook that already has its `webhook` event gets a `webhookReply` with the `error` `cancelled`, unless the journal of its scope is cleared too; one that has none is dropped silently.
- **SRV-168** MUST — Keep at most 1000 webhooks pending; record one over the limit as a `webhookReply` with an `error`.
- **SRV-169** MUST — Record a `webhook` event before each delivery is written, then a `webhookReply` with the reply's `status` or an `error`; both carry the outgoing request, its path without a `/__scope/{id}` prefix, the sending stub as `matchedStub` and the triggering request's scope.

## Events

One journal of events, across protocols.

- **SRV-178** MUST — Give each journal entry an `exchange`: the `seq` of the entry that began its exchange. A `request` and a `webhook` carry their own `seq`; `response`, `chunk`, `open`, `received`, `sent` and `close` carry that of their request or handshake; a `webhookReply` carries that of its `webhook`, or its own when none was recorded (SRV-168).
- **SRV-179** MUST — Name the time of a journal entry `timestampMs`, and describe each `type` as a variant of the admin API's `Event` schema, with its required fields.
- **SRV-180** MUST — Record a `response` with its `status` for each reply to a journaled request, `404`, `413`, `426` and `500` included, when the server hands the reply to the HTTP library, before the client can read any of it; it does not prove delivery, and its order relative to the stub's `webhook` events is not defined. An accepted WebSocket upgrade records `open` instead. `response`, `chunk` and `close` carry the method, path, scope and `matchedStub` of their request. A client that leaves during the `delayMs` of a buffered reply gets no `response`; a streamed reply is handed over before its delay, so leaving then records its `response` and an aborted `close`.
- **SRV-181** MUST — Give the `response` of every streamed reply (`stream`, `live` and streamed provider kinds) a `stream` id, and record one `close` when its body ends, before the client can read the end. `aborted` is true for a stub or live `abort`, and when the HTTP library drops the body before it ended or before a `content-length` set by the stub was reached; it is false otherwise, also when SRV-115 ends the stream. A disconnect noticed only after the body ended is not reported, and with a stub-set `content-length` the `close` may follow the client's read. A buffered reply records no `close`; a reply without a body (`HEAD`, `204`, `304`) has no `stream` and no `close`.
- **SRV-182** MUST — Set `aborted` on the `close` of a WebSocket: false when the client sent a close frame or the server decided to send one, even if it could not be written; true after `abort` or a connection lost without a close frame.
- **SRV-183** MUST — After `POST /__mokksy/reset`, record no `response`, `chunk` or `close` in the reset scopes for a request journaled before it. `DELETE /__mokksy/requests` stops nothing: replies in progress still record, with an `exchange` that is no longer in the journal.
- **SRV-184** MUST — Record reply bodies and stream chunks only when `MOKKSY_JOURNAL_RESPONSES` is `true` or the stub sets `recordResponse: true`; `recordResponse: false` overrides the variable, and replies without a stub follow it. The variable is `true` or `false` (default); startup fails for any other value. A buffered body is kept on its `response`; a stream records one `chunk` per frame when the HTTP library takes it, never joined, with the frame's payload without its framing as its body (SRV-149) and, for `sse`, its `event`. If the payload exceeds the SRV-6 limit, keep the `chunk` event without its payload and set `bodyDropped` to `tooLarge`. A `response` of a buffered reply whose body was not kept is marked `bodyDropped`: `notRecorded`, or `tooLarge` over the SRV-6 limit.

## Request log

- **SRV-120** MUST — Log each mock request's method, path, outcome and body to stderr; with `--quiet`, log no requests or responses.
- **SRV-121** MUST — Keep request header values and query strings out of the log (SRV-66).
- **SRV-122** MUST — Truncate a logged body after 2000 characters.
- **SRV-123** SHOULD — Color the log when stderr is a terminal; `NO_COLOR` disables color and `FORCE_COLOR` forces it. (manual)
