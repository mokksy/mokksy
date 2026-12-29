# Changelog

## Unreleased

### Breaking changes

- Admin API: journal entries are `Event` variants (`RequestEvent`, `WebhookReplyEvent`, `MessageEvent`,
  `ConnectionEvent`, `ResponseEvent`, `ChunkEvent`) instead of `JournalEntry`, and `receivedAtMs` is now `timestampMs`. Every entry has `exchange`,
  the `seq` of the request, handshake or webhook that began it; WebSocket `close` entries have `aborted`.
- All clients: `RecordedRequest.receivedAtMs` is now `timestampMs` (Python `timestamp_ms`).
- Rust: `JournalEntry` is now `Event`; `Engine::serve_message` takes the handshake's `exchange`,
  `SocketEvent` is now `StreamEvent` (`EventKind::Stream`), its `Close` is `{ status, aborted }`,
  `Engine::record_event` takes an optional stub, the `exchange` and why a body is missing, and `Engine::serve` fails
  with a `Miss`.
- All clients: `Event` no longer always has a request: `request` is `null` (Python `None`) except on `request`,
  `webhook` and `webhookReply` events. `EventQuery` is generic over the events it returns, and `awaitMessage` returns a
  `MessageEvent` instead of a `RecordedRequest` (`body`, `bodyBytes` and `binary` are unchanged; the handshake is
  `handshake`).
- The journal now records a `response` for every reply, so `events` queries without a `type` or `path` return more
  entries, and `MOKKSY_JOURNAL_MAX_ENTRIES` defaults to 200000.
  `MOKKSY_JOURNAL_MAX_BYTES` now also counts about 500 bytes per entry, so the default 64 MiB holds some 50000 small
  requests with their responses.


### Changed

- Server: the request journal is now bounded, by default to 200000 entries and 64 MiB (or 16 times the body limit).
  The oldest entries are dropped, so `requests()` can be shorter than a stub's match count, which stays exact.
  `verifyNoUnexpectedRequests` fails in every client when unmatched entries were dropped. Match counters are kept
  until the journal is cleared, so a long-lived server should still reset it.

### Added

- All clients: typed events (`RequestEvent`, `ResponseEvent`, `WebhookReplyEvent`, `MessageEvent`,
  `ConnectionEvent`), queries for them (`response`, `messageReceived`, `messageSent`, `streamChunk`,
  `connectionOpened`, `connectionClosed`, `webhook`, `webhookReply`) narrowed by `path`, `stream`, `exchange` and
  `status`, `awaitOrder` to wait for events in order, and `recordResponse` on stub builders.
- Server: every reply is journaled as a `response` with its status; a streamed one also records `close`, with
  `aborted`. `recordResponse` on a stub, or `MOKKSY_JOURNAL_RESPONSES=true`, keeps reply bodies and records each frame
  as a `chunk`. `events/query` filters by `exchange` and `status`. A reset stops late replies from being recorded.
- Server: `kind: "websocket"` stubs accept a WebSocket upgrade (`426` otherwise), play their `open` steps (text and
  binary frames, delays, `close` with code and reason, `abort`) and take live commands through `/__mokksy/streams`.
  The connection is journaled as `open`, `received`, `sent` and `close` events, which `events/query` filters by
  `stream`. `received` and `sent` entries say in `binary` whether the frame was text or binary, exposed as `binary`
  on the events and recorded requests of all four clients. `sent` is recorded once the write succeeds, so await it: a
  client may get the message a moment before the event is visible, and its answer's `received` may come first.
- Server: at most 10000 live commands, with payloads of 16 times `MOKKSY_MAX_BODY_BYTES`, wait for one live stream or WebSocket;
  more are refused (`429`, or an `error` message on `/__mokksy/streams/{id}/ws`).
- Server: `kind: "websocketMessage"` stubs match each message like a request and play their `steps` in reply; matched
  messages count in the stub's `matchCount`. A reply plays before any live command sent after its message's
  `received` event. More than 32 pending replies close the socket with `1008`.
- Rust: `Plan::Socket`, `Step::Close` and a `binary` flag on `Step::Chunk`; `command_of` returns a `Step`, replacing
  `Command`; `Engine::record_webhook` is now `record_event`.
- Rust: `Plan::Reply` (an extension kind returns it to answer WebSocket messages), `Engine::serve_message`,
  `Engine::register_reserving`, `SocketEvent::Received` and `Sent` (both with `binary`), `Stub::replies_to_messages` and `Request::stream`, the connection id of a WebSocket message.
- Server: a stub's `then` list sends HTTP webhooks after it matches, recorded as `webhook` and `webhookReply` events,
  which `EventQuery.any()` includes. Only loopback hosts and those in `MOKKSY_WEBHOOK_HOSTS` are accepted.
- Server: `POST /__mokksy/events/query` returns journal entries in order, filtered by path, stub, `afterSeq` and body
  matchers, with `limit`, a total count and a `Mokksy-Journal-Last-Seq` cursor. Every entry, also in `/requests` and `/unmatched`, has a `seq` and a `type`.
- All four clients: `verifyNoUnexpectedMessages()` fails on WebSocket messages that matched no stub, listing them
  (`GET /__mokksy/unmatched/messages`).
- Java and Kotlin clients: `webSocket(path)` with `onOpen`, `delayBetweenChunks`, `replyHeader` and `replyWebSocket`, `webSocketMessage(path)` with
  `replyMessages`, `StreamScript.chunkBytes` and `close`, `awaitWebSocket(path, timeout)` with `send`, `sendBytes`,
  `close`, `abort` and `awaitMessage`, and `RecordedRequest.bodyBytes()`.
- TypeScript and Python clients: the same WebSocket API (`webSocket`/`web_socket`, `webSocketMessage`/`web_socket_message`,
  `awaitWebSocket`/`await_web_socket`, `chunkBytes`/`chunk_bytes`, `close`, `bodyBytes()`/`body_bytes()`).
- Server: `requests?stub=` of a `websocketMessage` stub lists the messages it matched, and `unmatched?stub=` the
  messages that came closest, so `requests()` and verification failures cover messages.
- Every client: `events`, `awaitEvent`, `awaitEvents`, `verifyEvents`, `verifyNoEvents` and `verifyOrder` with
  `EventQuery` (including `where` with your own predicate), and `RegisteredStub.awaitRequests`. Waits default to
  5 seconds. Python uses snake_case names and seconds.
- Server: `MOKKSY_JOURNAL_MAX_ENTRIES` and `MOKKSY_JOURNAL_MAX_BYTES` set the journal limits.
- Server: `GET /__mokksy/unmatched` reports dropped entries in `Mokksy-Journal-Dropped-Unmatched`.
- Server: `GET /__mokksy/openapi.yaml` returns the admin API's OpenAPI document,
  `rust/crates/mokksy-client/openapi.yaml`, which gained tags and fuller descriptions.
- Rust: `mokksy::app_with_journal_limits`, `mokksy::JournalLimits` and `Engine::with_journal_limits`.

## 1.0.0-alpha.2

### Breaking changes

The chat builders of all providers now share one API in every client. Recompile Java and Kotlin tests.

- `maxTokens` (Python `max_tokens`) is now `maxOutputTokens` (`max_output_tokens`) on OpenAI chat, Anthropic and Ollama,
  including the Kotlin `messages { }` and `responses { }` blocks. Kotlin Ollama now takes a `Long`.
- Java and Kotlin: Ollama `toolCalls(json)` is replaced by `toolCall(name, arguments, id)`.
- TypeScript and Python: Gemini `replyFunctionCalls`, the `functionCalls` option and `GeminiFunctionCall` are replaced by
  `toolCall(...)` before `replyToolCalls()`, `replyText` or `replyStream`. `replyParts(...)` and the `parts` option are
  replaced by `part(...)` before `replyParts()` or any other reply.
- TypeScript: `replyToolCalls()` rejects when no `toolCall` was added. Tool call arguments must be JSON values.
- Kotlin: `ResponsesReply` is replaced by the common `Reply`, whose property is `text`.
- Kotlin: a reply block sets `text`, and a stream block `chunks`, for every provider. `content` and `responseChunks` of
  Gemini (`GeminiReply`, `GeminiStreamReply`) and the aliases `assistantContent` and `responseChunks` are removed.
- Java and Kotlin: `temperature` and `topP` match within 1e-6 on every provider, like the other clients, so values sent as
  32-bit floats match.
- TypeScript: call `MokksyClient.open`, `connect` and `shared` on the class; passed as a bare callback they fail.
- Server: a tool call `id` that is not a string, and `ollama.embed` vectors that are not arrays of numbers, are rejected
  at registration.
- Server: Ollama replies follow the real API: `eval_count` is the number of words in the reply instead of 1, tool calls
  carry `function.index`, and embed replies have no `created_at`.

### Changed

- License changed from Elastic-2.0 to Apache-2.0.
- Server: stream steps use the live command shape, `{"action": "chunk" | "error" | "abort", "data"?, "dataBase64"?,
  "event"?, "delayMs"?}`. The step keys `chunk`, `error` and `abort` are rejected with a `400`; every client sends the
  new shape.
- Server: live commands reject `delayMs`, and `abort` and `close` reject payloads and event names.
  HTTP returns `400` for malformed commands. WebSocket replies explain the rejection in the `error` field.
- Server: `/__mokksy/kinds` omits the default for `raw.contentType` because it depends on the payload.
- Server: a request body that is not UTF-8 is no longer matched or journaled as a lossy string. `bodyContains` and the
  `text` matcher read its exact bytes, and its journal `body` is `null` unless it parses as a form or multipart body.
- Rust: `Request.body` is a `RequestBody`, built with `RequestBody::new(raw, parsed)`: `raw()` is the exact body, a
  `RawBody` (`Text` or `Binary`), and `json()` or `value()` the parsed body (`value()` gives unparsed text as a string,
  copied once on first use). `Request.text` is removed. `Engine::serve` takes an `Arc<Request>`, and
  `record_unmatched` is now `record_too_large`.
- Rust: `Plan::Body.body` is `Vec<u8>`, and `Plan::Binary` is removed.
- Python: `LiveStream.chunk(None)` sends JSON `null`, as `StreamScript.chunk(None)` does, instead of an empty frame.
- Java: `requests()` and `unmatchedRequests()` on `MokksyServer`, and `RegisteredStub.requests()`, return
  `List<RecordedRequest>` instead of a JSON `String`, and throw `IllegalStateException` when the server refuses.
- Java: `register(json)` and `agentCard(...)` return a `RegisteredStub` instead of the stub id; call `id()` for the id.
- Java: `verifyNoUnexpectedRequests()` lists each unexpected request with the conditions its closest stub failed.
- Kotlin: `requests()` and `unmatchedRequests()` on `MokksyServer`, and `RegisteredStub.requests()`, return
  `List<RecordedRequest>` instead of a JSON `String`, and throw `IllegalStateException` when the server refuses.
- Kotlin: `register(json)` and `agentCard(...)` return a `RegisteredStub` instead of the stub id; read `id` for the id.
- Kotlin: `verifyNoUnexpectedRequests()`, on the server and on `A2aMock`, lists each unexpected request with the
  conditions its closest stub failed.
- Kotlin: `kotlinx-serialization-json` is an `api` dependency, since `RecordedRequest.body()` returns a `JsonElement`.

### Added

- Server: `dataBase64` on stream steps and live commands, and `bodyBase64` on `raw` replies (default content type
  `application/octet-stream`), send exact bytes. Payloads are never decoded under any framing, so invalid UTF-8, NUL
  bytes and malformed JSON reach the client as given.
- Server: `contentType` on `stream` and `live` overrides the framing's content type.
- Server: journal entries keep the exact body as `bodyText` (UTF-8) or `bodyBase64` (anything else), and mark a `413`
  with `"bodyDropped": "tooLarge"`.
- TypeScript: `stream(path)`, `StreamScript` and `awaitLiveStream(path, timeout)` for scripted and live streams.
- Java: `RecordedRequest` and `ClosestStub`, with `body()`, `body(type)`, `body(pointer)` and `body(pointer, type)`
  for reading the request body as text, through a JSON pointer, or as your own type.
- Java: `RegisteredStub.verify(times)`, which lists the unmatched requests that came closest to the stub.
- Kotlin: `RecordedRequest` and `ClosestStub`; `body()` returns the body as a `JsonElement` and `body(pointer)` the
  value at a JSON pointer, to decode with `Json.decodeFromJsonElement<T>()`.
- Kotlin: `RegisteredStub.verify(times)`, which lists the unmatched requests that came closest to the stub.
- `ChatApi`: the interface of the OpenAI chat, OpenAI Responses, Anthropic, Gemini and Ollama chat builders, for
  provider-neutral test helpers.
- `toolCall` takes an optional call id, and its arguments may be left out.
- `topP` and `systemMessageContains` on the Responses builder, and `respondsStream { }` for it in Kotlin.
- TypeScript: `MokksyClient` can be subclassed: `open`, `connect`, `shared` and `scope` return the subclass, and
  `defaultBinary()` names the binary it starts. `Stub` is exported for custom builders.
- Rust: `mokksy::cli::run` starts the command line with a custom provider registry.
- Rust: `mokksy::cli::run_with` also takes a function that adds routes, such as a WebSocket handler, to the server.
- TypeScript: `geminiPath` builds the Gemini route of a model, so a subclass can return its own `GeminiStub`.
- Server: Anthropic messages carry every field of the current API, such as `stop_details`, `container`, cache token
  counts and the `caller` of a tool call. Streamed tool arguments start with an empty `input_json_delta`.
- Server: `ollama.chat.stream` and `gemini.generate.stream` stubs with `toolCalls` may leave out `chunks`.

## 1.0.0-alpha.1

First alpha of Mokksy 1.0. APIs may change before 1.0.

### Breaking changes

- The mock server is rewritten in Rust and ships as a standalone `mokksy` binary. Tests drive it over HTTP through
  the admin API (`/__mokksy/*`).
- The `ai-mocks-*` Kotlin modules (`dev.mokksy.aimocks`) are removed. Use the new clients; JVM artifacts are now
  published under `dev.mokksy`.
- Gemini is stubbed by model on the official `generateContent` and `streamGenerateContent` routes. The `genai()` and
  `generateContent {}` DSL, the `stopReason` DSL properties, the `stopReason`/`functionCalls` server aliases, raw
  `{function}` Ollama tool-call input and the legacy YAML `response:` config format are removed.

### Added

- Server binaries for Linux x86_64 and arm64 (static musl), macOS arm64 and Windows x86_64.
- Docker image `mokksy/mokksy` for Linux amd64 and arm64.
- Clients:
  - Java: `dev.mokksy:mokksy`
  - Kotlin Multiplatform (JVM, macOS arm64): `dev.mokksy:mokksy-kotlin`
  - TypeScript: `@mokksy/mokksy`
  - Python: `mokksy`, with a pytest plugin
- `dev.mokksy:mokksy-server`: the server binaries in a jar with a Java launcher.
- MCP and A2A 1.0 mocks.
- OpenAI Responses (including SSE), embeddings and moderation; Gemini embeddings, function calls, usage, blocked
  prompts and Vertex AI routes; Ollama generate and embed.
- Stub verification and a request journal in the admin API.
- Stubs can be declared in the server's config file.
- Scripted and live streams, and cleartext HTTP/2 next to HTTP/1.1.
