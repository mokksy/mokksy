# Client contracts

The shared requirements apply to Java and Kotlin. TypeScript and Python adopt them as their specs and tags state; some builders exist only in some clients (for example `bodyContains` and `stub(method, path)` are not in TypeScript). The Python spec lists the ones it adopts and the ones it excludes. [Java client](java-client.md) · [Kotlin client](kotlin-client.md) · [Python client](python-client.md) · [Server contract](mokksy.md)

## Start and connect

- **CLIENT-10** MUST — `connect(url)` checks health with a 5 s timeout and throws `IllegalStateException` when the check fails.
- **CLIENT-11** MUST — `close()` stops a server this client started and leaves a connected remote server running. TypeScript `close()` and `[Symbol.asyncDispose]` are asynchronous and resolve once that process has exited, killing it forcibly if it does not stop within 5 s.
- **CLIENT-13** MUST — Java, Kotlin/JVM, TypeScript and Python local launchers honor `MOKKSY_BIN` before their default executable lookup. An explicit binary argument takes precedence. An unusable selected override fails the launch. Apply JAVA-11 on the JVM.

## Integration-test fixtures

- **CLIENT-12** MUST — Java, Kotlin/JVM, TypeScript and Python expose `open()` with optional `url` and `binary` settings. Resolve each explicit setting before its environment counterpart (`MOKKSY_URL` or `MOKKSY_BIN`). If a URL was supplied, connect and report an invalid or unreachable URL as a setup error. Otherwise launch locally under CLIENT-13. Shared integration fixtures using caller-managed servers register, verify and clean up within per-test scopes. `start()` always launches locally and `connect(url)` always uses its explicit URL.
- **CLIENT-65** MUST — Java, Kotlin/JVM and TypeScript expose `shared()`, which starts one server per process on first use under CLIENT-12 and returns a view of it to every caller. Closing that view leaves the server running. `stopShared()` and process exit stop only a server that `shared()` started locally and leave a remote server running; after `stopShared()` the next `shared()` starts or connects again.
- **CLIENT-69** MUST — In TypeScript, `open`, `connect`, `shared` and `scope` called on a subclass of `MokksyClient` return that subclass. A subclass names the binary `open` and `shared` start by default with `defaultBinary()`; an explicit `binary` still wins. `shared()` and `stopShared()` keep one server per class.

## HTTP stubs

- **CLIENT-26** MUST — Offer `stub(method, path)` for GET, POST, PUT, PATCH, DELETE, HEAD and OPTIONS. Support a 200 text reply, a status-only reply, and a body reply with a content type and optional headers (SRV-72, SRV-73). Body replies require a status that permits content.
- **CLIENT-21** MUST — Expose `header`, `bodyContains`, `once` and `delay` on HTTP, stream and provider builders. `matchEquals` takes a JSON literal, `matchContains` searches selected scalar leaves and `matchNear` compares numbers.
- **CLIENT-93** MUST — Stub builders are immutable: every method that returns a builder returns a copy of the same class with the change and leaves the receiver unchanged, and no `reply*` method changes its builder. A Kotlin request-spec block returns the builder holding everything set in it.
- **CLIENT-22** MUST — `register(json)` submits raw stub JSON for server validation, including deliberately malformed payloads. Return a `RegisteredStub` on success, as `agentCard` does, or throw `IllegalStateException` with the server's response on rejection.
- **CLIENT-23** MUST — `replyError` replies with the given status, body and content type.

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
- **CLIENT-66** MUST — Omit from the stub payload every field equal to its OpenAPI default (SRV-144), and send the minimal payloads of `rust/crates/mokksy-client/fixtures/` for the same calls.

## Scopes

- **CLIENT-50** MUST — `scope()` returns a client whose `baseUrl()` and admin calls are limited to a new, unique scope (SRV-100, SRV-103).
- **CLIENT-51** MUST — Closing a scope removes its stubs and requests and leaves the server running. TypeScript closes a scope with `close()` or `await using`; closing it again has no effect.

## Scripted and live streams

- **CLIENT-60** MUST — `replyScript` sends the chunks, errors and aborts of a `StreamScript` with their delays. TypeScript delays are milliseconds.
- **CLIENT-61** MUST — `awaitLiveStream(path, timeout)` returns a handle once a stream is open on `path`.
- **CLIENT-62** MUST — `awaitLiveStream(path, timeout)` throws `IllegalStateException` (TypeScript `Error`) when the deadline expires. The timeout covers the entire wait, including a stalled server response. TypeScript timeouts are milliseconds.
- **CLIENT-63** MUST — `LiveStream` sends `chunk`, `error`, `close` and `abort`, and throws `IllegalStateException` (TypeScript `Error`) when the server rejects the command.

## WebSockets

- **CLIENT-84** MUST — `webSocket(path)` offers the HTTP matchers, `onOpen(script)`, `delayBetweenChunks` (also on message stubs), `replyHeader(name, value)` for the handshake response (the `101`, such as its subprotocol, or the `replyError` refusal) and `replyWebSocket()`; `webSocketMessage(path)` offers the HTTP matchers, `once` and `replyMessages(script)`, and throws for `replyError`, which would register an HTTP stub (TypeScript `Error`). A script sends binary frames (`chunkBytes`) and closes with an optional code and reason (`close`). `error` steps are rejected at registration like any other stub the server refuses.
- **CLIENT-85** MUST — `awaitWebSocket(path, timeout)` returns a connection once a WebSocket is open on `path`, failing as CLIENT-62 does. A client returns each connection once, the oldest open one first; a client of the whole server also gets those of every scope. It offers `send`, `sendBytes`, `close`, `abort`, which throw as CLIENT-63 does, and `awaitMessage(timeout)` and `awaitMessageEvent(timeout)` (Python `await_message` and `await_message_event`). Both share one cursor and return the next received message, skipping messages the journal dropped, or throw `AssertionError` once the timeout passes. The former returns a `RecordedRequest` with the message body and handshake metadata, and the latter returns a `MessageEvent`. Both expose the exact bytes in `bodyBytes()`.
- **CLIENT-86** MUST — Events and recorded requests expose the journal's `binary` (SRV-160) as `binary`: whether the frame of a `received` or `sent` message was binary, and no value (`null`, Python `None`) on other entries.

## Events

`(later)` marks what is not built yet. Python uses snake_case names.

- **CLIENT-88** MUST — An `Event` has `seq`, `type`, `timestampMs`, `method`, `path`, `scope`, `matchedStub`, `stream` and `exchange`, and `request()`, `body`, `bodyDropped`, `status`, `error`, `binary`, `code`, `reason`, `aborted` and `eventName` (the SSE event of a `chunk`), which give no value where they do not apply. `request()` has a value on `request`, `webhook` and `webhookReply` only.
- **CLIENT-89** MUST — `EventQuery.any()` returns `Event`s; `request` and `webhook` queries return `RequestEvent`, `response` `ResponseEvent`, `webhookReply` `WebhookReplyEvent`, `messageReceived`, `messageSent` and `streamChunk` `MessageEvent`, `connectionOpened` and `connectionClosed` `ConnectionEvent`. `handshake()` gives the handshake on `open`, `received`, `sent` and a WebSocket `close`, and no value on `chunk` and an HTTP `close`. `streamChunk` finds only recorded chunks (SRV-184), so their absence proves nothing when recording is off. An unknown `type` reads as a plain `Event`.
- **CLIENT-90** MUST — Narrow an `EventQuery` by `path`, `stream(id)`, `exchange(event)` and `status(code)`.
- **CLIENT-91** MUST — `awaitOrder(timeout, queries...)` returns one event per query, each recorded after the one before it, within one shared timeout; unrelated events may come between. The first query starts at the oldest retained event, and each takes the earliest match after both the previous one and its own `after` event. It throws `AssertionError` naming the unmet query, the last matched `seq` and the latest events, and says the result is unknown when events that could match were dropped (SRV-150). Dropped events neither end the wait nor fail an order that was found.
- **CLIENT-92** MUST — Stub builders offer `recordResponse(boolean)`, sent as `recordResponse` (SRV-184).

## Journal and provider matching

- **CLIENT-34** MUST — `RegisteredStub.verify(times)` counts the matches since the journal was cleared, including those of consumed `once` stubs and of dropped entries. A mismatch also names the count of dropped unmatched entries (SRV-150). On a mismatch, throw `AssertionError` with expected and actual counts. List unmatched requests that name this stub as closest (SRV-143), including method, path and failed conditions, or report that none came close.
- **CLIENT-35** MUST — Journal reads (`requests()`, `unmatchedRequests()` and `RegisteredStub.requests()`) return typed requests with `method`, `path`, `headers`, `query`, `scope`, `matchedStub`, `closestStub` and `timestampMs` (Python `timestamp_ms`), and throw `IllegalStateException` (TypeScript `Error`, Python `MokksyError`) when the server refuses. `body()` returns the whole body. `body(pointer)` resolves an RFC 6901 JSON pointer; a missing path, invalid escape or invalid array index gives no value, and a nonempty pointer without a leading `/` throws `IllegalArgumentException` (TypeScript `Error`, Python PY-30). TypeScript returns a `JsonValue` and `undefined` for no value. Kotlin returns a `JsonElement`: `JsonNull` for JSON null or a request without a body, and `null` for no value. Java returns a `String`: the content of a JSON string, or the JSON text of any other value, and `null` for no value, JSON null or a request without a body. `body(type)` and `body(pointer, type)` convert the same value to `type`, keep JSON integers in untyped targets such as `Map` as `Long`, and throw `IllegalArgumentException` when the JSON does not fit `type`, such as `1.5` as `Integer`, or when the constructor of `type` throws. Otherwise Java conversion follows Gson's rules, with no custom adapters: for example, an unknown enum constant gives `null`.
- **CLIENT-36** MUST — Provider builders expose only the provider's sampling parameters. Use `matchNear` for `temperature`, `topP` and Gemini `topK`. Use `matchEquals` for `seed`, `maxOutputTokens` and Ollama and Anthropic `topK`. Where the provider accepts a `stream` flag, `replyText` and `replyStream` select their respective values and use the provider's default if the flag is absent. Give `replyError` priority 1 so it wins against an equally specific reply, and make it answer the streaming and the non-streaming requests of that endpoint.
- **CLIENT-64** MUST — Include compiled JavaScript and type declarations in `dist/` so Node 22.18+ can import the installed tarball outside the workspace.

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
