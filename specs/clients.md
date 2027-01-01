# Client contracts

The shared requirements apply to Java and Kotlin. TypeScript and Python adopt them as their specs and tags state. All four have the [client API](#client-api). [Java client](java-client.md) · [Kotlin client](kotlin-client.md) · [Python client](python-client.md) · [Server contract](mokksy.md)

## Start and connect

- **CLIENT-10** MUST — `connect(url)` checks health with a 5 s timeout and throws `IllegalStateException` when the check fails.
- **CLIENT-11** MUST — `close()` stops a server this client started and leaves a connected remote server running. TypeScript `close()` and `[Symbol.asyncDispose]` are asynchronous and resolve once that process has exited, killing it forcibly if it does not stop within 5 s.
- **CLIENT-13** MUST — Java, Kotlin/JVM, TypeScript and Python local launchers honor `MOKKSY_BIN` before their default executable lookup. An explicit binary argument takes precedence. An unusable selected override fails the launch. Apply JAVA-11 on the JVM.

## Integration-test fixtures

- **CLIENT-12** MUST — Java, Kotlin/JVM, TypeScript and Python expose `open()` with optional `url` and `binary` settings. Resolve each explicit setting before its environment counterpart (`MOKKSY_URL` or `MOKKSY_BIN`). If a URL was supplied, connect and report an invalid or unreachable URL as a setup error. Otherwise launch locally under CLIENT-13. Shared integration fixtures using caller-managed servers register, verify and clean up within per-test scopes. `start()` always launches locally and `connect(url)` always uses its explicit URL.
- **CLIENT-65** MUST — Java, Kotlin/JVM and TypeScript expose `shared()`, which starts one server per process on first use under CLIENT-12 and returns a view of it to every caller. Closing that view leaves the server running. `stopShared()` and process exit stop only a server that `shared()` started locally and leave a remote server running; after `stopShared()` the next `shared()` starts or connects again.
- **CLIENT-69** MUST — In TypeScript, `start`, `open`, `connect`, `shared` and `scope` called on a subclass of `Mokksy` return that subclass (`scope` without its `scope`, CLIENT-94). A subclass names the binary `start`, `open` and `shared` launch by default with `defaultBinary()`; an explicit `binary` still wins. `shared()` and `stopShared()` keep one server per class. Stub builders and the `Gemini` group can be subclassed, and their methods keep the subclass type.

## HTTP stubs

- **CLIENT-26** MUST — Offer HTTP stubs for GET, POST, PUT, PATCH, DELETE, HEAD and OPTIONS: by the methods of CLIENT-95. Support a 200 text reply, a status-only reply, and a body reply with a content type and optional headers (SRV-72, SRV-73). Body replies require a status that permits content.
- **CLIENT-21** MUST — Expose `header`, `bodyContains` and `once` on HTTP, stream and provider builders. Take body conditions with `body` (CLIENT-97) and delays as reply options (CLIENT-101). Kotlin sets all matchers inside a block (KT-84).
- **CLIENT-93** MUST — Stub builders are immutable: every method that returns a builder returns a copy of the same class with the change and leaves the receiver unchanged, and no `reply*` method changes its builder. Invoking a Kotlin builder with a block returns a copy holding everything set in it as well.
- **CLIENT-22** MUST — `register(json)` submits raw stub JSON for server validation, including deliberately malformed payloads. Return a `RegisteredStub` on success, as `agentCard` does, or throw `IllegalStateException` with the server's response on rejection.
- **CLIENT-23** MUST — `replyError` takes a status and the error (CLIENT-104, CLIENT-119); a given body and content type go through `reply` or `replyText` of an HTTP stub.

## Registration and verification

- **CLIENT-30** MUST — Return a `RegisteredStub` from every builder `reply*` method and Kotlin DSL reply block.
- **CLIENT-31** MUST — `matchCount()` and `requests()` cover only the requests that stub served.
- **CLIENT-32** MUST — `remove()` and `removeStub(id)` return `false` when the stub is already gone.
- **CLIENT-33** MUST — Remove a stub whose id contains URL-reserved or non-ASCII characters.
- **CLIENT-40** MUST — `verifyNoUnexpectedRequests()` throws `AssertionError` listing the unmatched requests, if any.
- **CLIENT-41** MUST — `verifyNoUnmatchedStubs()` throws `AssertionError` when a registered stub has not matched since the journal was cleared.
- **CLIENT-73** MUST — `verifyNoUnexpectedRequests()` also throws `AssertionError`, naming the count, when the server reports dropped unmatched entries (SRV-150). Unmatched WebSocket messages are not counted; CLIENT-87 covers them.
- **CLIENT-87** MUST — `verifyNoUnexpectedMessages()` throws `AssertionError` listing each WebSocket message that matched no stub, with its text and the conditions its closest stub failed, or naming the count of dropped ones (SRV-177).
- **CLIENT-80** MUST — `events(query)` returns the journal entries that meet an `EventQuery` (path, serving stub, after an event, body matchers, and `where` with a predicate the client applies) as `Event`s (CLIENT-88). `awaitEvents(query, count, timeout)` returns the first `count` of them and `awaitEvent(query, timeout)` the first one, or throws `AssertionError` listing the latest events with their exchange and, when present, stream IDs once the timeout passes; the timeout defaults to 5 seconds here and in CLIENT-82. Dropped events do not end the wait, and no query of a wait runs past a second after the timeout, so a slow or silent server fails it (listing the latest events for the message may add a second); this holds for CLIENT-81 and CLIENT-82 too.
- **CLIENT-81** MUST — `verifyEvents(query, times)` checks the exact count and `verifyNoEvents(query, during)` that none appears within `during`; both throw `AssertionError` when events that could match were dropped (SRV-150). `verifyOrder(queries...)` throws `AssertionError` unless each query has an event after the one matched by the previous query; other events may come between.
- **CLIENT-82** MUST — `RegisteredStub.awaitRequests(times, timeout)` returns once the stub has served at least `times` requests, or throws `AssertionError` as CLIENT-34 does.
- **CLIENT-42** MUST — `reset()` removes stubs and requests, and throws `IllegalStateException` when the server refuses.
- **CLIENT-66** MUST — Omit from the stub payload every field equal to its OpenAPI default (SRV-144), and send the minimal payloads of `rust/crates/mokksy-client/fixtures/` for the same calls. A client that does not have the API of a fixture yet lists it as pending.

## Scopes

- **CLIENT-50** MUST — `scope()` returns a client whose `baseUrl()` and admin calls are limited to a new, unique scope (SRV-100, SRV-103).
- **CLIENT-51** MUST — Closing a scope removes its stubs and requests and leaves the server running. TypeScript closes a scope with `close()` or `await using`; closing it again has no effect.

## Scripted and live streams

- **CLIENT-60** MUST — `replyScript` of `stream(path)` sends the messages, raw bytes, errors and aborts of a `StreamScript` with their delays, and that of `sse(path)` the events, comments, raw bytes, errors and aborts of an `SseScript`; the step that sends a message is `send` (CLIENT-112). `SseScript.send` and `error` take the `event`, `id` and `retry` of the event, which a `StreamScript` has no form for. TypeScript delays are milliseconds.
- **CLIENT-61** MUST — `awaitConnection(timeout)` of the stub a `replyLive` returned (CLIENT-126) returns a handle once the server holds a connection that stub opened. Each connection is returned once, the oldest open one first.
- **CLIENT-62** MUST — `awaitConnection(timeout)` throws `IllegalStateException` (TypeScript `Error`, Python `MokksyError`) when the deadline expires. The timeout covers the entire wait, including a stalled server response. TypeScript timeouts are milliseconds.
- **CLIENT-63** MUST — `LiveStream` has the methods `send`, `sendRaw`, `error`, `close` and `abort`, and throws `IllegalStateException` (TypeScript `Error`, Python `MokksyError`) when the server rejects the command. `LiveSse`, the handle of an `sse` stub, is a `LiveStream` whose `send` and `error` also take `event`, `id` and `retry`, and which adds `comment`.

## WebSockets

- **CLIENT-84** MUST — `webSocket(path)` offers the HTTP matchers and `replyHeader(name, value)` for the handshake response (the `101`, such as its subprotocol, or the `replyError` refusal). Message stubs offer the HTTP matchers and `once`. Stub both as CLIENT-114 says, a script carries `chunkDelayMs` (Python `chunk_delay`, Java `new StreamScript(chunkDelay)`, Kotlin `StreamScript(chunkDelay)`), and a message stub has no `replyError`. A script sends binary frames (`sendBytes`, Python `send_bytes`) and closes with an optional code and reason (`close`). `error` steps are rejected at registration like any other stub the server refuses.
- **CLIENT-85** MUST — `awaitConnection(timeout)` of the stub that `webSocket(path).onOpen().reply(script)` returned returns a connection once that stub opened one, failing as CLIENT-62 does, each once and the oldest open one first. It offers `send`, `sendBytes`, `close`, `abort`, which throw as CLIENT-63 does, and `awaitMessage(timeout)` and `awaitMessageEvent(timeout)` (Python `await_message` and `await_message_event`). Both share one cursor and return the next received message, skipping messages the journal dropped, or throw `AssertionError` once the timeout passes. The former returns a `RecordedRequest` with the message body and handshake metadata, and the latter returns a `MessageEvent`. Both expose the exact bytes in `bodyBytes()`.
- **CLIENT-86** MUST — Events and recorded requests expose the journal's `binary` (SRV-160) as `binary`: whether the frame of a `received` or `sent` message was binary, and no value (`null`, Python `None`) on other entries.

## Events

Python uses snake_case names.

- **CLIENT-88** MUST — An `Event` has `seq`, `type`, `timestampMs`, `method`, `path`, `scope`, `matchedStub`, `stream` and `exchange`, and `request()`, `body`, `bodyDropped`, `status`, `error`, `binary`, `code`, `reason`, `aborted` and `eventName` (the SSE event of a `chunk`), which give no value where they do not apply. `request()` has a value on `request`, `webhook` and `webhookReply` only.
- **CLIENT-89** MUST — `EventQuery.any()` returns `Event`s; `request` and `webhook` queries return `RequestEvent`, `response` `ResponseEvent`, `webhookReply` `WebhookReplyEvent`, `messageReceived`, `messageSent` and `streamChunk` `MessageEvent`, `connectionOpened` and `connectionClosed` `ConnectionEvent`. `handshake()` gives the handshake on `open`, `received`, `sent` and a WebSocket `close`, and no value on `chunk` and an HTTP `close`. `streamChunk` finds only recorded chunks (SRV-184), so their absence proves nothing when recording is off. An unknown `type` reads as a plain `Event`.
- **CLIENT-90** MUST — Narrow an `EventQuery` by `path`, `stream(id)`, `exchange(event)` and `status(code)`.
- **CLIENT-91** MUST — `awaitOrder(timeout, queries...)` returns one event per query, each recorded after the one before it, within one shared timeout; unrelated events may come between. The first query starts at the oldest retained event, and each takes the earliest match after both the previous one and its own `after` event. It throws `AssertionError` naming the unmet query, the last matched `seq` and the latest events, and says the result is unknown when events that could match were dropped (SRV-150). Dropped events neither end the wait nor fail an order that was found.
- **CLIENT-92** MUST — Stub builders offer `recordResponse(boolean)`, sent as `recordResponse` (SRV-184).

## Journal and provider matching

- **CLIENT-34** MUST — `RegisteredStub.verify(times)` counts the matches since the journal was cleared, including those of consumed `once` stubs and of dropped entries. A mismatch also names the count of dropped unmatched entries (SRV-150). On a mismatch, throw `AssertionError` with expected and actual counts. List unmatched requests that name this stub as closest (SRV-143), including method, path and failed conditions, or report that none came close.
- **CLIENT-35** MUST — Journal reads (`requests()`, `unmatchedRequests()` and `RegisteredStub.requests()`) return typed requests with `method`, `path`, `headers`, `query`, `scope`, `matchedStub`, `closestStub` and `timestampMs` (Python `timestamp_ms`), and throw `IllegalStateException` (TypeScript `Error`, Python `MokksyError`) when the server refuses. `body()` returns the whole body. `body(pointer)` resolves an RFC 6901 JSON pointer; a missing path, invalid escape or invalid array index gives no value, and a nonempty pointer without a leading `/` throws `IllegalArgumentException` (TypeScript `Error`, Python PY-30). TypeScript returns a `JsonValue` and `undefined` for no value. Kotlin returns a `JsonElement`: `JsonNull` for JSON null or a request without a body, and `null` for no value. Java returns a `String`: the content of a JSON string, or the JSON text of any other value, and `null` for no value, JSON null or a request without a body. `body(type)` and `body(pointer, type)` convert the same value to `type`, keep JSON integers in untyped targets such as `Map` as `Long`, and throw `IllegalArgumentException` when the JSON does not fit `type`, such as `1.5` as `Integer`, or when the constructor of `type` throws. Otherwise Java conversion follows Gson's rules, with no custom adapters: for example, an unknown enum constant gives `null`.
- **CLIENT-36** MUST — Provider builders expose only the provider's sampling parameters. Match `temperature`, `topP` and Gemini `topK` within a tolerance (SRV-51), and `seed`, `maxOutputTokens` and Ollama and Anthropic `topK` by equality. Where the provider accepts a `stream` flag, `replyText` and `replyStream` select their respective values and use the provider's default if the flag is absent. Give `replyError` priority 1 so it wins against an equally specific reply, and make it answer the streaming and the non-streaming requests of that endpoint.
- **CLIENT-64** MUST — Include compiled JavaScript and type declarations in `dist/` so Node 22.18+ can import the installed tarball outside the workspace.

## Client API

- **CLIENT-94** MUST — Name the server handle `Mokksy`, with `start`, `connect`, `open` and `shared`, and a scoped handle `MokksyScope`, which has no `scope()`. Java and Kotlin have a sealed `MokksyClient` base for both, and a TypeScript subclass's `scope()` returns the subclass type without `scope` (CLIENT-69).
- **CLIENT-95** MUST — Offer `get`, `post`, `put`, `patch`, `delete`, `head` and `options(path)` for HTTP stubs in place of `stub(method, path)`.
- **CLIENT-96** MUST — Offer `query(name, value)` wherever `header` is offered.
- **CLIENT-97** MUST — Offer `body(pointer, valueOrMatch)` in place of `matchEquals`, `matchContains` and `matchNear`, with `pointer` as in SRV-47. A plain value means equals and is a native value, so a Java `String` is a JSON string, not JSON text; there is no raw-JSON overload. `Match.contains(text)` follows SRV-50, `Match.matches(regex)` is a whole-value regex on string values (SRV-139) and `Match.near(x, epsilon?)` follows SRV-51 with epsilon `1e-6` by default. `Match` is final with a private constructor, or the closest the language has.
- **CLIENT-98** MUST — Fail a `body` equality against JSON null before any request, with `IllegalArgumentException` (Java, Kotlin), `Error` (TypeScript) or `ValueError` (Python).
- **CLIENT-99** MUST — Offer `priority(n)` and `named(name)` on every stub builder.
- **CLIENT-100** MUST — Declare replies with `reply`, `replyText`, `replyStream` and `replyError`, plus `replyJson` and `replyStatus` on HTTP stubs and `replyScript` and `replyLive` for raw streams, in every client, each where the endpoint accepts it; `replyEmbeddings` and the MCP and A2A reply verbs keep their names. No `reply*` method takes a destination, and none is named `replyWith`.
- **CLIENT-101** MUST — Set reply data (`text`, `chunks`, `toolCall`, `finishReason`, `messageId`, `delay`, `chunkDelay`; errors `message`, `type`, `retryAfter`, `json`; TypeScript `delayMs`, `chunkDelayMs`, `retryAfterMs`) on the reply, not on the matcher builder, with separate types for whole, stream and error replies.
- **CLIENT-102** MUST — Take reply data in the idiom of the language: a Java lambda, a Kotlin `{ }` block, a TypeScript object or Python keyword-only arguments. Every reply verb, MCP, A2A and embeddings included, takes delay and other options as a trailing argument: a Java overload such as `replyText(text, r -> ..)`, TypeScript `replyText(text, {delayMs})` and Python `delay=`.
- **CLIENT-104** MUST — On a plain HTTP stub, `replyError` takes a status from 400 to 599 and exactly one of `message`, sent as `text/plain`, or `json`, sent as `application/json`.
- **CLIENT-105** MUST — `replyError` has priority 1 and, where the competing replies carry a `stream` condition, an always-true one of its own, so that it ties with a reply on conditions (CLIENT-36). An explicit `priority(n)`, 0 included, replaces only the number: the added condition stays. On Gemini, at equal priority a reply with an exact path beats the error, whose path is a regular expression.
- **CLIENT-106** MUST — Send `retryAfter` of an error reply, provider error kinds included, as a `retry-after` header that the client puts in the reply `headers`, in whole seconds rounded up.
- **CLIENT-107** MUST — Offer `verifyAtLeast(times)`, which passes when the stub served `times` or more requests, and `verifyNever()`, the same as verifying 0, on `RegisteredStub`, failing as CLIENT-34 does; TypeScript `verify` takes a plain number, as in `verify(1)`.
- **CLIENT-108** MUST — Reject at type check: in every client, `chunkDelay` on a whole reply (Java `r.chunkDelay(..)`, Kotlin `chunkDelay =`, TypeScript `chunkDelayMs`, Python `chunk_delay=`), `text` on a stream or error reply, `scope()` on a `MokksyScope` and `verify` on a builder that has no reply; in TypeScript and Python also an empty `reply`. (manual)
- **CLIENT-109** MUST — Fail a value that types cannot check, such as a negative duration or a body on status 204, 205 or 304, before any request, with `IllegalArgumentException` (Java, Kotlin), `Error` (TypeScript) or `ValueError` (Python, PY-43). An empty `reply` in Java and Kotlin fails the same way.
- **CLIENT-110** MUST — Closing a scope that holds an unfinished stub (a builder neither extended nor answered) first resets the scope, then fails with `IllegalStateException` (Java, Kotlin), `Error` (TypeScript) or `MokksyError` (Python), naming the line that created the builder.
- **CLIENT-111** MUST — Keep an earlier test failure when CLIENT-110 fails too: Java adds it to that failure with `addSuppressed`; in TypeScript under `await using` the runtime reports a `SuppressedError` that carries the close failure and keeps the test's failure as `suppressed`, while a plain `close()` cannot see an earlier failure and always throws; Python `with scope` and Kotlin `withScope` fail on it only when the block succeeded, and otherwise only log it.
- **CLIENT-112** MUST — Name the step that transmits a message `send` in `StreamScript`, `LiveStream` and WebSocket scripts and connections, in place of `chunk`.
- **CLIENT-113** MUST — After `close` or `abort`, give a script a type with no further steps. An ended `SseScript` is not an ended `StreamScript`, so neither compiles as the reply of the other's stub.
- **CLIENT-114** MUST — Stub WebSocket replies with `webSocket(path).onOpen().reply(script)`, which accepts an empty script, and `webSocket(path).onMessage().<matchers>.reply(script)`, in place of `onOpen(script).replyWebSocket()` and `webSocketMessage(path).replyMessages(script)`. `replyHeader` and `replyError` for the handshake stay on the `webSocket(path)` builder. Mark messaging experimental in 1.0.
- **CLIENT-115** MUST — Let the public API grow without breaking users: Java reply types are sealed or package-private, Kotlin publishes no data classes and no default arguments in functions (overloads instead), new TypeScript fields are optional and literal unions open, and Python reply arguments are keyword-only. (manual)
- **CLIENT-116** MUST — Run one scenario in every client with the official OpenAI SDK, retries disabled: a `once` 429 reply ("Slow down", `retryAfter` 1 s) and a reply "Snowy", both for model `gpt-4o` and a user message containing "Tallinn", so the first call raises 429 and the second returns "Snowy"; a request for `gpt-4o` whose user message contains "weather" (and not "Tallinn") gets the tool call `get_weather {"city":"Tallinn"}`; `verify(1)` on the "Snowy" stub passes.
- **CLIENT-121** MUST — List in `CHANGELOG.md` each breaking change of this API and of the wire names, with its replacement. (manual)
- **CLIENT-122** MUST — Write `Match` factories qualified (`Match.contains`) in docs and examples, never imported statically or by name. (manual)
- **CLIENT-123** MUST — A single-valued matcher shortcut replaces the condition an earlier shortcut added on the same body pointer, in its place, so the last value wins. This covers `model`, `temperature`, `topP`, `maxOutputTokens`, `seed`, `topK`, `userId`, `taskType`, `outputDimensionality`, `method`, `toolName`, `promptName` and `resourceUri`. In Kotlin, assigning the property replaces it and `null` removes it. `body(pointer, ..)`, the `*Contains` matchers and `toolResult` always add a condition, and a shortcut never removes one of them.
- **CLIENT-125** MUST — `sse(path)` stubs server-sent events (SRV-189) for any HTTP method, with `replyScript(SseScript)` and `replyLive()`. `stream(path)` stays a `POST` stub with `ndjson` or `raw` framing, raw by default.
- **CLIENT-126** MUST — Type a registered stub by its reply, with the same hierarchy and names in every client: `replyLive` and `webSocket(path).onOpen().reply` return a `LiveStub<C>`, a `RegisteredStub` with `awaitConnection(timeout)`, where `C` is `LiveStream`, `LiveSse` or `WebSocketConnection`; every other reply returns a `RegisteredStub`. `LiveStub<LiveSse>` serves wherever a helper takes any live stream (Java `LiveStub<? extends LiveStream>`), chained calls on a handle keep its type, and a stub finds only its own connections.

## Former requirement IDs

The generated language specifications used separate IDs for these shared requirements.

| Current | Former Java | Former Kotlin |
| --- | --- | --- |
| CLIENT-10 | JAVA-15 | KT-11 |
| CLIENT-11 | JAVA-16, JAVA-17 | — |
| CLIENT-20 | JAVA-20 | KT-20 |
| CLIENT-21 | JAVA-21 | KT-21 |
| CLIENT-22 | JAVA-22 | KT-22 |
| CLIENT-23 | JAVA-23 | KT-23 |
| CLIENT-24 | JAVA-24 | KT-24 |
| CLIENT-25 | JAVA-25 | KT-25 |
| CLIENT-30 | JAVA-30 | KT-50 |
| CLIENT-31 | JAVA-31 | KT-51 |
| CLIENT-32 | JAVA-32 | KT-52 |
| CLIENT-33 | JAVA-33 | KT-53 |
| CLIENT-40 | JAVA-40 | KT-60 |
| CLIENT-41 | JAVA-41 | KT-61 |
| CLIENT-42 | JAVA-42 | KT-62 |
| CLIENT-50 | JAVA-50 | KT-70 |
| CLIENT-51 | JAVA-51 | KT-72 |
| CLIENT-60 | JAVA-60 | KT-80 |
| CLIENT-61 | JAVA-61 | KT-81 |
| CLIENT-62 | JAVA-62 | — |
| CLIENT-63 | JAVA-63 | KT-83 |
