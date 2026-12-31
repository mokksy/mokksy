# Changelog

## Unreleased

### Breaking changes

- **Wire names.** Old names are not accepted as aliases; the server rejects them with `400`, and a YAML stub file
  that uses one stops the start. Upgrade the server and clients together.
  - Stub field `respond` -> `reply` (admin API and YAML; errors now say `reply.kind`).
  - Action `chunk` -> `send` in `stream`, `websocket` and `websocketMessage` steps and in live stream commands.
    `chunk` journal events, `chunks` and `chunkDelayMs` are unchanged.
  - OpenAPI schemas `Respond` -> `Reply` and `Matcher` -> `Match`, which renames the generated Rust and Python types.
    The stub field `match` is unchanged.
- **Immutable stub builders.** In all four clients every builder method, such as a matcher, `once`, `delay` or
  `toolCall`, returns a changed copy and leaves the builder as it was. Code that discards the result now has no
  effect: chain the calls or keep the returned builder. This applies inside a Kotlin `messages { }` or
  `responses { }` block too, where `userMessageContains("x")` still counts but `.once()` on its result does not.
  A TypeScript subclass must keep what its builder methods set in ordinary properties, not `#private` ones, and
  change them through `copy`. A Java subclass of `Stub` with its own mutable collection must replace it, not
  mutate it, because copies are shallow.
- **TypeScript `close()` is asynchronous.** `await` it, or use `await using`; `[Symbol.dispose]` is gone from
  `MokksyClient` and `MokksyServer`. Closing a `scope()` now removes its stubs and requests. `close()` sends `SIGKILL` to a server that has not exited
  after 5 s.
- **Journal API.** The OpenAPI `JournalEntry` schema is now `Event`. Rename `receivedAtMs` to `timestampMs`
  in wire readers and on `RecordedRequest` (Python `timestamp_ms`).
- **Client events.** `EventQuery` is generic over the event it selects. Only request, webhook, and webhook reply
  events expose `Event.request`. Use `body` or `bodyBytes` for payloads and `handshake` for WebSocket handshake
  metadata. `EventQuery.any()` now includes HTTP responses and stream closes, so one request can produce
  multiple events and affect exact-count checks. Use `EventQuery.request` or `requests()` for request-only checks.
- **Rust extensions.** `JournalEntry` becomes `Event`. `EventKind::Socket` becomes `EventKind::Stream`, and
  `SocketEvent` becomes `StreamEvent` with `Close { status, aborted }`. Use `Engine::record_event` in place of
  `record_webhook` and pass the optional stub, exchange, and body omission reason. It returns `None` for an
  event suppressed by a reset. `Engine::serve` returns a `Miss` on failure, and
  `Engine::serve_message` takes the handshake's exchange. `command_of` returns a `Step` in place of `Command`.

- **TypeScript client API reshaped.** No old name is kept.
  - `MokksyClient` -> `Mokksy`; `scope()` returns a `MokksyScope`, which has no `scope()`. `Mokksy.start()` is new.
  - `openaiChat()`, `openaiResponses()`, `openaiEmbeddings()`, `openaiModeration()` -> `openai.chat()`, `responses()`,
    `embeddings()`, `moderations()`; `anthropicMessages()` -> `anthropic.messages()`; `ollamaChat()`, `ollamaGenerate()`,
    `ollamaEmbed()` -> `ollama.chat()`, `generate()`, `embed()`.
  - `gemini(model, apiVersion, {project, location})` -> `gemini.vertex(project, location).generateContent(apiVersion).model(model)`;
    `geminiEmbed(model)` -> `gemini.embedContent().model(model)`; `replyTokenCount(n)` -> `gemini.countTokens().model(model).reply(n)`;
    `geminiPath` and the `gemini` override of a subclass -> override `get gemini()` with a subclass of `Gemini`.
  - `matchEquals(p, v)`, `matchContains(p, s)`, `matchNear(p, x)` -> `body(p, v)`, `body(p, Match.contains(s))`,
    `body(p, Match.near(x))`, on stubs and `EventQuery`. A `null` value is rejected.
  - Builder `delay`, `delayBetweenChunks`, `toolCall`, `finishReason`, `messageId`, `usage`, `part`, `safetyRating`, `category`,
    `responseId` -> fields of the reply: `delayMs`, `chunkDelayMs`, `toolCall`, `finishReason`, `messageId`, `usage`, `part`,
    `safetyRating`, `category`, `responseId`. `chunkDelayMs` of a script goes to `new StreamScript({ chunkDelayMs })`.
  - `replyToolCalls()` -> `reply({ toolCall })` or `replyStream([], { toolCall })`; `replyParts()` -> `reply({ part })`;
    `replyBlocked(r)`, `replyBlockedStream(r)` -> `reply({ blockReason: r })`, `replyStream([], { blockReason: r })`;
    `replyFlagged(f)` -> `moderations().reply({ flagged: f })`.
  - `replyError(status, body, contentType)` -> `replyError(status, { message, type?, retryAfterMs? })`, which sends the
    provider's error body; MCP, A2A, stream, HTTP and WebSocket stubs take `{ message }` or `{ json }`. A custom error
    body goes through `post(path)` with matchers at least as specific as the competing reply's, such as
    `.body("/stream", false)` for a client that sends the flag, then `replyError(status, { json })`. A `replyError` now
    has priority 1 on every stub.
  - `StreamScript.chunk`, `chunkBytes`, `delay` -> `send`, `sendBytes`, `delayMs`; `LiveStream.chunk` -> `send`. A negative
    delay or a fractional one fails in the client. A script is immutable: each step returns a new one. After `close` or
    `abort` a script has no further steps. `LiveStream.send(data, event)` -> `send(data, { event })`.
  - `toolCall` takes one call or a non-empty list, and a Gemini `blockReason` goes with no content.
  - `webSocket(p).onOpen(script).replyWebSocket()` -> `webSocket(p).onOpen().reply(script)`;
    `webSocketMessage(p)...replyMessages(script)` -> `webSocket(p).onMessage()...reply(script)`.
  - `verify({ times: n })` -> `verify(n)`; `verifyAtLeast` and `verifyNever` are new.
  - Closing a scope fails when one of its stub builders was neither extended nor answered.
  - A subclass of `Stub` registers with `answer(kind, fields, route)` in place of `reply(..)`, and takes `replyError` from
    `PlainStub` or `ProviderStub`.
- **Python client API reshaped.** No old name is kept.
  - `MokksyClient` and `MokksyServer` -> `Mokksy` (`MokksyServer.start()` -> `Mokksy.start()`); `scope()` and the pytest
    `mokksy` fixture return a `MokksyScope`, which has no `scope()`.
  - `stub(method, path)` -> `get`, `post`, `put`, `patch`, `delete`, `head` or `options(path)`; the `Method` type is gone.
    `reply_text(body, content_type=..)` -> `reply(body=.., headers={"content-type": ..})`, and `reply_text` needs a text.
  - `match_equals(p, v)`, `match_contains(p, s)`, `match_near(p, x)` -> `body(p, v)`, `body(p, Match.contains(s))`,
    `body(p, Match.near(x))`, on stubs and `EventQuery`.
  - `openai.moderation()` -> `openai.moderations()`; `gemini.generate(model)` -> `gemini.generate_content().model(model)`;
    `gemini.embed(model)` -> `gemini.embed_content().model(model)`; `reply_token_count(n)` ->
    `gemini.count_tokens().model(model).reply(n)`.
  - Builder `delay`, `delay_between_chunks`, `tool_call`, `finish_reason`, `usage`, `part`, `safety_rating`, `category`,
    `response_id` -> keyword arguments of the reply: `delay`, `chunk_delay`, `tool_call` (a `ToolCall` or a tuple),
    `finish_reason`, `usage`, `part`, `safety_rating` (`SafetyRating`), `category` (`ModerationCategory`), `response_id`.
  - `reply_tool_calls()` -> `reply(tool_call=..)` or `reply_stream([], tool_call=..)`; `reply_parts()` -> `reply(part=..)`;
    `reply_blocked(r)`, `reply_blocked_stream(r)` -> `reply(block_reason=r)`, `reply_stream([], block_reason=r)`;
    `reply_flagged(f)` -> `moderations().reply(flagged=f)`.
  - `reply_error(status, body, content_type)` -> `reply_error(status, message=.., type=.., retry_after=..)`, which sends
    the provider's error body; MCP, A2A, stream, HTTP and WebSocket stubs take `message=` or `json=`. A `reply_error`
    now has priority 1 on every stub, and its status is 400 to 599.
  - `StreamScript.chunk`, `chunk_bytes` -> `send`, `send_bytes`; `LiveStream.chunk` -> `send`. A script is immutable, and
    after `close` or `abort` it has no further steps. A pause between steps is `StreamScript(chunk_delay=..)`.
  - `web_socket(p).on_open(script).reply_web_socket()` -> `web_socket(p).on_open().reply(script)`;
    `web_socket_message(p)...reply_messages(script)` -> `web_socket(p).on_message()...reply(script)`.
  - Closing a scope fails when one of its stub builders was neither extended nor answered.
- **Java client API reshaped.** No old name is kept.
  - `MokksyServer` -> `Mokksy` (`start`, `open`, `connect`, `shared`); `scope()` returns a `MokksyScope`, which has no
    `scope()`. `MokksyClient` is now their sealed base, so `MokksyClient.start()` is gone.
  - `stub(method, path)` -> `get`, `post`, `put`, `patch`, `delete`, `head` or `options(path)`. `replyHeader` on an HTTP
    stub and `BodyStatus` are gone: `reply(r -> r.status(..).body(..).header(..))`, `replyText(text, r -> r.header(..))`,
    `replyStatus(code)`. `replyJson(status, body)` -> `replyJson(value, r -> r.status(status))`; a `String` is a JSON
    string, not JSON text.
  - `matchEquals(p, literal)`, `matchContains(p, s)`, `matchNear(p, x)` -> `body(p, value)`, `body(p, Match.contains(s))`,
    `body(p, Match.near(x))`, on stubs and `EventQuery`. `null` is rejected.
  - `openai().moderation()` -> `openai().moderations()`; `seed` takes a `long`.
  - `gemini().model(m[, apiVersion])` -> `gemini().generateContent([apiVersion]).model(m)`; `embed(m[, apiVersion])` ->
    `embedContent([apiVersion]).model(m)`; `replyTokenCount(n[, cached])` -> `countTokens().model(m).reply(n[, cached])`.
    `generate(path)`, `stream(path)` and `GeminiStub.vertexPath` are gone: use `generateContent(apiVersion)`,
    `vertex(project, location)` and `model(m)`. `modelVersion` is gone: the reply reports the model of the route.
  - Builder `delay`, `delayBetweenChunks`, `toolCall`, `finishReason`, `messageId`, `usage`, `part`, `safetyRating`,
    `category`, `responseId`, `bareEvents` -> the lambda of the reply: `delay`, `chunkDelay`, `toolCall(name, Map)`,
    `finishReason`, `messageId`, `usage(Map)`, `part(Map)`, `safetyRating`, `category`, `responseId`,
    `replyBareEvents(..)`. `usage`, `part` and tool arguments are native values, not JSON text.
  - `replyToolCalls()` -> `reply(r -> r.toolCall(..))` or `replyStream(List.of(), r -> r.toolCall(..))`; `replyParts()` ->
    `reply(r -> r.part(..))`; `replyBlocked(x)`, `replyBlockedStream(x)` -> `reply(r -> r.blockReason(x))`,
    `replyStream(List.of(), r -> r.blockReason(x))`; `replyFlagged(f)` -> `moderations().reply(r -> r.flagged(f))`.
  - A moderation or embeddings `reply` takes its delay the same way; `replyEmbeddings` with options takes a
    `List<float[]>`.
  - `ollama()...stream(boolean)` is gone: `replyText` answers `stream: false`, `replyStream` a stream.
  - `replyError(status, body, contentType)` -> `replyError(status, message)` or `replyError(status, message, e ->
    e.type(..).retryAfter(..))` on provider stubs, which send the provider's error body; MCP, A2A, stream, HTTP and
    WebSocket stubs take `replyError(status, message)` or `replyError(status, e -> e.json(value))`. A custom provider
    error body goes through `post(path)` with matchers at least as specific as the competing reply's. A `replyError`
    now has priority 1 on every stub, and its status is 400 to 599.
  - `replyResult`, `replyResultAsSse` and `replyEvents` of MCP and A2A take native values (`Map`, `List`), not JSON text.
  - `StreamScript.chunk`, `chunkBytes` -> `send`, `sendBytes`; `LiveStream.chunk` -> `send`. A script is immutable, and
    after `close` or `abort` it has no further steps. A pause between steps is `new StreamScript(chunkDelay)`.
  - `webSocket(p).onOpen(script).replyWebSocket()` -> `webSocket(p).onOpen().reply(script)`;
    `webSocketMessage(p)...replyMessages(script)` -> `webSocket(p).onMessage()...reply(script)`. After `replyHeader`
    there is no `onMessage()`.
  - `ChatApi` is `ChatApi<S, R, T, E>`, with the types of the whole and streamed reply and of the `replyError` options.
  - Closing a scope fails when one of its stub builders was neither extended nor answered.
- **Kotlin client API reshaped.** No old name is kept.
  - `MokksyServer` -> `Mokksy` (`start`, `open`, `connect`, `shared`); `scope()` returns a `MokksyScope`, which has no
    `scope()`, and `withScope` passes one. `MokksyClient` is now their sealed base.
  - `openai()`, `anthropic()`, `gemini()`, `ollama()` are properties: `openai.chat()`.
  - Matchers are set only inside a block, on the stub or on the call that creates it: `.model("m").seed(1)` ->
    `chat { model = "m"; seed = 1 }`, `stub.header(..)` -> `post(p) { header(..) }`. `once`, `priority`, `named` and
    `recordResponse` stay on the builder. `ChatStub<*>` in your signatures -> `ChatApi<*, *, *, *>`.
  - `stub(HttpStub.Method.X, path)` -> `get`, `post`, `put`, `patch`, `delete`, `head` or `options(path)`.
    `reply(body, status, contentType, headers)` -> `replyText(body)`, `replyJson(value)`, `reply { body; status; header(..) }`;
    `reply(status)` -> `replyStatus(status)`; `HttpStub.BodyStatus` is gone.
  - `matchEquals(p, literal)`, `matchContains(p, s)`, `matchNear(p, x)` -> `body(p, value)`, `body(p, Match.contains(s))`,
    `body(p, Match.near(x))`, on stubs and `EventQuery`. `null` is rejected.
  - `responds { }`, `respondsStream { }` -> `reply { }`, `replyStream { }`; `respondsError { status; body }` ->
    `replyError(status) { message = ..; type = ..; retryAfter = .. }`, which sends the provider's error body. MCP, A2A and
    stream stubs take `{ message }` or `{ json }`. A custom provider error body goes through `post(path)` with matchers
    at least as specific as the competing reply's. A `replyError` now has priority 1 on every stub, and its status is
    400 to 599.
  - Builder `delay`, `delayBetweenChunks`, `toolCall`, `finishReason`, `messageId`, `usage`, `part`, `safetyRating`,
    `category`, `responseId`, `bareEvents` -> fields of the reply: `delay`, `chunkDelay`, `toolCall(name, Map)`,
    `finishReason`, `messageId`, `usage`, `part(Map)`, `safetyRating`, `category(name, score, vararg inputTypes)`,
    `responseId`, `replyBareEvents(..)`.
  - `replyToolCalls()` -> `reply { toolCall(..) }`; `replyParts()` -> `reply { part(..) }`; `replyBlocked(x)`,
    `replyBlockedStream(x)` -> `reply { blockReason = x }`, `replyStream { blockReason = x }`; `replyTokenCount(n, c)` ->
    `gemini.countTokens { model = m }.reply(n, c)`; `replyFlagged(f)` -> `moderations() reply { flagged = f }`.
  - Embeddings `responds { embeddings(..) }` -> `replyEmbeddings(vararg FloatArray) { delay = .. }`.
  - `openai.moderation()` -> `openai.moderations()`; `containsInputImageWithUrl`, `containsInputFileWithNamed`,
    `containsInputFileWithId` -> `inputContains(..)` (a JVM `URL` of an image: `inputContainsImage(url)`).
  - `gemini().model(m, apiVersion)` -> `gemini.generateContent(apiVersion) { model = m }`; `embed(m, apiVersion)` ->
    `gemini.embedContent(apiVersion) { model = m }`. `generate(path)`, `stream(path)`, `vertexPath` and `modelVersion`
    are gone: use `vertex(project, location)` and `model`.
  - `ollama ... stream(boolean)` is gone: `replyText` answers `stream: false`, `replyStream` a stream.
  - `mcp().method(..).toolName(..)` -> `mcp { method = ..; toolName = .. }`. `replyResult`, `replyEvents` of MCP and A2A
    take any native JSON value (`Map`, `List`, a primitive), not JSON text: a `String` is a JSON string. The typed A2A `responds { }` -> `reply { }`, and
    `delayBetweenChunks` -> `chunkDelay`.
  - `StreamScript.chunk`, `chunkJson`, `chunkBytes` -> `send`, `send`, `sendBytes`; `LiveStream.chunk` -> `send`. Step
    delays and close codes go in the step's block. A script is immutable, and after `close` or `abort` it has no further
    steps. A pause between steps is `StreamScript(chunkDelay)`.
  - `webSocket(p).onOpen(script).replyWebSocket()` -> `webSocket(p).onOpen().reply(script)`;
    `webSocketMessage(p)...replyMessages(script)` -> `webSocket(p).onMessage { }.reply(script)`.
  - `seed` takes a `Long` on OpenAI and Ollama, and `topK` on Ollama. `responseId` is a string or a number.
  - No published function has default arguments and no published type is a `data class`. Recompile.
  - Closing a scope fails when one of its stub builders was neither extended nor answered.
- **`once` wins a tie.** Among matching stubs that tie on scope, conditions, `priority` and path exactness, a `once`
  stub now beats one that is not, even if registered later. Raise the other stub's `priority` to keep it first.

### Added

- **Python.** `query`, `priority`, `named`, `verify_at_least` and `verify_never`.
- **TypeScript.** `get`, `post`, `put`, `patch`, `delete`, `head` and `options(path)` stubs; `query`, `bodyContains`,
  `priority` and `named` on every stub builder.
- **Provider error replies.** The kinds `openai.error`, `anthropic.error`, `gemini.error` and `ollama.error` take
  `status`, `message` and an optional `type` (not Ollama), and reply with the provider's error body. Add
  `retry-after` with `headers`.
- **Unified event journal.** Query HTTP requests and replies, stream lifecycle events, WebSocket traffic, and webhooks
  in sequence order. An exchange ID ties each event to its originating request, handshake, or webhook. The
  `/__mokksy/events/query` endpoint supports type, path, stub, exchange, stream, status, and body filters, plus
  `afterSeq` and `limit`. It returns the total match count and a `Mokksy-Journal-Last-Seq` cursor.
- **Event assertions in all four clients.** Read, await, count, verify absence, or verify order with `EventQuery`.
  `awaitOrder` waits for a sequence under one timeout, and failures include exchange and stream IDs.
  `RegisteredStub.awaitRequests` waits for matches to one stub. Event waits default to five seconds.
- **HTTP response recording.** Status and stream closure are recorded by default. Set `recordResponse(true)` on a
  stub or `MOKKSY_JOURNAL_RESPONSES=true` on the server to capture response bodies and stream chunks.
  `recordResponse(false)` overrides the server setting.
- **WebSocket mocks in all four clients.** Use `webSocket` for upgrades, `webSocket(path).onMessage()`
  (Kotlin: `webSocket(path).onMessage`) for scripted replies,
  and `awaitWebSocket` for live commands. The journal records opens, text and binary messages, and closes.
  `awaitMessageEvent` returns the typed message and shares a cursor with `awaitMessage`, which still returns
  `RecordedRequest`. A scripted reply runs before live commands issued after its message was recorded.
  Use `verifyNoUnexpectedMessages` to check for unmatched messages.
- **Outgoing webhooks.** A stub's `then` list sends HTTP webhooks and records delivery results.
  The server accepts loopback hosts and hosts listed in `MOKKSY_WEBHOOK_HOSTS`.
- **Rust WebSocket extensions.** Custom reply kinds can use `Plan::Socket` and `Plan::Reply`. Stream steps
  support close frames and binary chunks. Message requests expose the connection ID through `Request::stream`.
- **Admin API reference.** Read the running server's OpenAPI document at `GET /__mokksy/openapi.yaml`.

### Changed

- **Bounded history.** One server journal shares a budget of 200,000 events and an estimated 64 MiB across
  all event types and scopes. The default byte budget grows to 16 times `MOKKSY_MAX_BODY_BYTES` when that is
  larger. Mokksy drops the oldest events when either limit is exceeded. Stub match counts stay exact until
  clear or reset, but absence checks can fail if matching events may have been dropped. Configure the budgets
  with `MOKKSY_JOURNAL_MAX_ENTRIES` and `MOKKSY_JOURNAL_MAX_BYTES`, or `JournalLimits` in Rust.
- **Reset.** Pending replies cannot append response, chunk, or close events after a reset in their scope.
  Clearing the request journal alone leaves in-flight recording active.
- **Live command limits.** Each stream or WebSocket can queue up to 10,000 live commands with a payload budget
  of 16 times `MOKKSY_MAX_BODY_BYTES`. A WebSocket closes with `1008` if queuing another scripted reply would exceed 32 pending replies.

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
