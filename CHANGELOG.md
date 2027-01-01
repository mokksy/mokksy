# Changelog

## 1.0.0-alpha.3

### Breaking changes

The client API is reshaped in every client, and some wire names changed with it. No old name is kept as an alias.
Upgrade the server and the clients together, and recompile Java and Kotlin tests.

**A `stream` or `live` stub without `framing` now sends raw bytes, not server-sent events.** Use the kind `sse` or
`sse.live`, or `sse(path)` in a client. `framing: sse` is rejected with `400`, and so are `event` steps on a `stream`.

#### Wire format and admin API

| Was | Now |
| --- | --- |
| Stub field `respond` (admin API and YAML stub files; errors said `respond.kind`) | `reply` (`reply.kind`). The server rejects `respond` with `400`, and a YAML file that uses it stops the start |
| Reply kind `sse` with `frames: [{event?, data}]` | Kind `sse` with `steps: [{"action": "send", "event"?, "id"?, "retryMs"?, "data"}]`; `frames` is rejected with `400` |
| Kinds `stream` and `live` with `framing: sse`, their default | Kinds `sse` and `sse.live`. `stream` and `live` take `ndjson` or `raw`, the default |
| Action `chunk` in `stream`, `websocket` and `websocketMessage` steps and in live stream commands | `send`. `chunk` journal events, `chunks` and `chunkDelayMs` are unchanged |
| OpenAPI schemas `Respond` and `Matcher`, and the generated Rust and Python types of those names | `Reply` and `Match`. The stub field `match` is unchanged |
| OpenAPI schema `JournalEntry`, field `receivedAtMs` | `Event`, field `timestampMs`; on `RecordedRequest` too (Python `timestamp_ms`) |

#### Server behaviour and Rust extensions

| Was | Now |
| --- | --- |
| Of two stubs that tie on scope, conditions, `priority` and path exactness, the first registered answered | A `once` stub beats a permanent one, even if registered later. Raise the `priority` of the permanent stub to keep it first |
| An admin call that takes `scope` ignored unknown query parameters, so a typo such as `?scop=a` covered every scope | `400`, and nothing changes |
| Rust: `respond` field of `StubSpec` and `Stub` | `reply` |
| Rust: `JournalEntry` | `Event` |
| Rust: `EventKind::Socket`, `SocketEvent` | `EventKind::Stream`, and `StreamEvent` with `Close { status, aborted }` |
| Rust: `Engine::record_webhook` | `Engine::record_event`, which also takes the optional stub, exchange and body omission reason, and returns `None` for an event suppressed by a reset |
| Rust: `Engine::serve`, `Engine::serve_message`, `command_of` | `serve` returns a `Miss` on failure, `serve_message` takes the exchange of the handshake, and `command_of` returns a `Step` in place of `Command` |

#### All clients

| Was | Now |
| --- | --- |
| `replyLive()` returned a `RegisteredStub`, and `awaitLiveStream(path, timeout)` found the connection (Python `reply_live`, `await_live_stream`) | `replyLive()` returns a `LiveStub`; call `awaitConnection(timeout)` (`await_connection`) on it |
| `awaitWebSocket(path, timeout)` (`await_web_socket`) | `awaitConnection(timeout)` on the stub that `webSocket(path).onOpen().reply(script)` returns |
| `stream(path)` for server-sent events, with `event` on its `send` | `sse(path)` with an `SseScript` and a `LiveSse`; `StreamScript` and `LiveStream` have no `event`, and there is no `SSE` framing |
| A builder method, such as a matcher or `once`, changed the builder | It returns a changed copy. Chain the calls or keep the returned builder: a discarded result has no effect |
| An unfinished builder was ignored | Closing a scope resets it, then fails when one of its builders was neither extended nor answered |
| `replyError(status, body, contentType)` on a provider stub | `replyError` with a status and a `message` (and `type`, except on Ollama, and a retry-after time), which sends the provider's error body. For a custom body use `post(path)` with matchers at least as specific as those of the competing reply, such as `/stream` equal to `false` for a client that sends the flag |
| `replyError(status, body, contentType)` on an MCP, A2A, stream, HTTP or WebSocket stub | `replyError` with a status and either a message or a JSON value |
| `replyError` had the priority of any stub, and took any status | It has priority 1 unless `priority` sets another, and the status is 400 to 599 |
| `EventQuery.any()` selected requests, messages and webhooks | It also selects HTTP responses and stream closes, so one request can produce several events. Use `EventQuery.request` or `requests()` to count requests |
| `EventQuery` of one event type, every event with a `request` | `EventQuery` is generic over the event it selects. Only request, webhook and webhook reply events have `request`; use `body` or `bodyBytes` for payloads and `handshake` for WebSocket handshake data |
| A second `model`, `temperature`, `topP`, `maxOutputTokens`, `seed`, `topK`, `taskType`, `method`, `toolName` and the like added a condition (Java, TypeScript, Python) | It replaces the earlier one, as Kotlin does. `*Contains` matchers and `body()` still add |
| `verifyNoUnmatchedStubs` on the JVM failed with the stub list as JSON | It lists one stub per line, and throws `IllegalStateException` if the server refuses the list |

#### Java

| Was | Now |
| --- | --- |
| `agentCard(cardJson)` with JSON text | A native value that becomes a JSON object, such as a `Map`. A `String` is refused with `IllegalArgumentException` |
| `MokksyServer` (`start`, `open`, `connect`, `shared`, `stopShared`) | `Mokksy` |
| `scope()` returns `MokksyServer` | It returns a `MokksyScope`, which has no `scope()`. `MokksyClient` is the sealed base of both |
| `stub(method, path)` | `get`, `post`, `put`, `patch`, `delete`, `head` or `options(path)` |
| HTTP `reply(body)`, `reply(status)` | `replyText(body)`, `replyStatus(status)` |
| HTTP `reply(BodyStatus, body, contentType[, headers])`, `replyHeader`, `BodyStatus` | `reply(r -> r.status(..).body(..).header(..))`, `replyText(text, r -> r.header(..))` |
| `replyJson(status, json)` | `replyJson(value, r -> r.status(status))`; a `String` is a JSON string, not JSON text |
| `matchEquals(p, literal)`, `matchContains(p, s)`, `matchNear(p, x)` on stubs and `EventQuery` | `body(p, value)`, `body(p, Match.contains(s))`, `body(p, Match.near(x))`; `null` is rejected |
| `openai().moderation()` | `openai().moderations()` |
| `gemini().model(m[, apiVersion])`, `embed(m[, apiVersion])` | `gemini().generateContent([apiVersion]).model(m)`, `gemini().embedContent([apiVersion]).model(m)` |
| `gemini().generate(path)`, `stream(path)`, `GeminiStub.vertexPath` | `generateContent(apiVersion)`, `vertex(project, location)` and `model(m)` |
| `modelVersion` | Gone: the reply reports the model of the route |
| Builder `delay`, `delayBetweenChunks`, `toolCall`, `finishReason`, `messageId`, `usage`, `part`, `safetyRating`, `category`, `responseId` | The same in the lambda of the reply, with `chunkDelay` for `delayBetweenChunks`: `toolCall(name, Map)`, `usage(Map)`, `part(Map)`. `usage`, `part` and tool arguments are native values, not JSON text |
| A2A `bareEvents` | `replyBareEvents(..)` |
| `replyToolCalls()` | `reply(r -> r.toolCall(..))` or `replyStream(List.of(), r -> r.toolCall(..))` |
| `replyParts()` | `reply(r -> r.part(..))` |
| `replyBlocked(x)`, `replyBlockedStream(x)` | `reply(r -> r.blockReason(x))`, `replyStream(List.of(), r -> r.blockReason(x))` |
| `replyFlagged(f)` | `moderations().reply(r -> r.flagged(f))` |
| `replyTokenCount(n[, cached])` | `gemini().countTokens().model(m).reply(n[, cached])` |
| `ollama()` `stream(boolean)` | Gone: `replyText` answers `stream: false`, `replyStream` a stream |
| `replyError(status, body, contentType)` | `replyError(status, message)`; provider stubs: `replyError(status, message, e -> e.type(..).retryAfter(..))`; other stubs: `replyError(status, e -> e.json(value))` |
| MCP and A2A `replyResult`, `replyResultAsSse`, `replyEvents` with JSON text | Native values (`Map`, `List`); a `String` is a JSON string |
| `StreamScript.chunk`, `chunkJson`, `chunkBytes`; `LiveStream.chunk` | `send`, `send` with a native value, `sendBytes`; `send` |
| A mutable `StreamScript`, with steps after `close` or `abort` | Each step returns a new script, and `close` or `abort` ends it. A pause between steps is `new StreamScript(chunkDelay)` |
| `webSocket(p).onOpen(script).replyWebSocket()` | `webSocket(p).onOpen().reply(script)`; a pause between its messages is `new StreamScript(chunkDelay)` |
| `webSocketMessage(p)...replyMessages(script)` | `webSocket(p).onMessage()...reply(script)`. After `replyHeader` there is no `onMessage()` |
| `ChatApi<S>`, `ChatStub<S>` | `ChatApi<S, R, T, E>`, `ChatStub<S, R, T, E>`, with the types of the whole and streamed reply and of the `replyError` options |
| `OllamaStub<S>` base class; `seed(int)` and `topK(int)` on Ollama, `seed(int)` on OpenAI | Gone: use the concrete Ollama stubs or `ChatApi`. `seed` and `topK` take a `long` |

#### Kotlin

| Was | Now |
| --- | --- |
| `agentCard(prefix, cardJson)` with JSON text | `agentCard([prefix,] card)` with a native value, such as a `Map` or `JsonObject`. A `String` is refused with `IllegalArgumentException` |
| `MokksyServer` (`start`, `open`, `connect`, `shared`, `stopShared`) | `Mokksy` |
| `scope()` returns, and `withScope` passes, a `MokksyServer` | A `MokksyScope`, which has no `scope()`. `MokksyClient` is the sealed base of both |
| `openai()`, `anthropic()`, `gemini()`, `ollama()` | Properties; endpoints stay functions: `openai.chat()` |
| Fluent matchers, such as `.model("m").seed(1)` or `stub.header(..)`, `stub.bodyContains(..)` | Matchers only inside a block, on the stub or on the call that creates it: `chat { model = "m"; seed = 1 }`, `post(p) { header(..) }`. `once`, `priority`, `named` and `recordResponse` stay on the builder |
| `ChatStub<*>` in your signatures, `OllamaStub` base class | `ChatApi<*, *, *, *>` |
| `stub(HttpStub.Method.X, path)`, `HttpStub.Method` | `get`, `post`, `put`, `patch`, `delete`, `head` or `options(path)` |
| `reply(body, status, contentType, headers)`, `reply(status)`, `HttpStub.BodyStatus` | `replyText(body)`, `replyJson(value)`, `reply { body; status; header(..) }`, `replyStatus(status)` |
| `matchEquals(p, literal)`, `matchContains(p, s)`, `matchNear(p, x)` on stubs and `EventQuery` | `body(p, value)`, `body(p, Match.contains(s))`, `body(p, Match.near(x))`; `null` is rejected |
| `responds { }`, `respondsStream { }`, also on the typed A2A steps | `reply { }`, `replyStream { }` |
| `respondsError { status; body }` | `replyError(status) { message = ..; type = ..; retryAfter = .. }`; MCP, A2A and stream stubs take `{ message }` or `{ json }` |
| Reply types `Reply`, `StreamReply`, `openai.EmbeddingsReply`, `openai.ModerationReply` | Per-provider types such as `ChatReply`, `ChatStreamReply`, `GeminiReply` and `OllamaChatReply`; `ReplyOptions`; `ModerationReply` in `dev.mokksy.kotlin.client` |
| Builder or reply `delayBetweenChunks` | `chunkDelay` in the reply |
| Builder `delay`, `toolCall`, `finishReason`, `messageId`, `usage`, `part`, `safetyRating`, `category`, `responseId` | Fields of the reply: `delay`, `toolCall(name, Map)`, `finishReason`, `messageId`, `usage`, `part(Map)`, `safetyRating`, `category(name, score, vararg inputTypes)`, `responseId` (a string or a number) |
| A2A `bareEvents` | `replyBareEvents(..)` |
| `replyToolCalls()` | `reply { toolCall(..) }` or `replyStream { toolCall(..) }` |
| `replyParts()` | `reply { part(..) }` |
| `replyBlocked(x)`, `replyBlockedStream(x)` | `reply { blockReason = x }`, `replyStream { blockReason = x }` |
| `replyFlagged(f)` | `moderations() reply { flagged = f }` |
| `replyTokenCount(n, c)` | `gemini.countTokens { model = m }.reply(n, c)` |
| Embeddings `responds { embeddings(..) }` | `replyEmbeddings(vararg FloatArray) { delay = .. }` |
| `openai.moderation()` | `openai.moderations()` |
| `containsInputImageWithUrl`, `containsInputFileWithNamed`, `containsInputFileWithId` | `inputContains(..)`; for a JVM `URL` of an image, `inputContainsImage(url)` |
| `gemini().model(m, apiVersion)`, `embed(m, apiVersion)` | `gemini.generateContent(apiVersion) { model = m }`, `gemini.embedContent(apiVersion) { model = m }` |
| `gemini().generate(path)`, `stream(path)`, `vertexPath`, `modelVersion` | `vertex(project, location)` and `model`; the reply reports the model of the route |
| `ollama` `stream(boolean)` | Gone: `replyText` answers `stream: false`, `replyStream` a stream |
| `mcp().method(..).toolName(..)` | `mcp { method = ..; toolName = .. }` |
| MCP and A2A `replyResult`, `replyEvents` with JSON text | Any native JSON value (`Map`, `List`, a primitive); a `String` is a JSON string |
| `StreamScript.chunk`, `chunkJson`, `chunkBytes`; `LiveStream.chunk` | `send`, `send`, `sendBytes`; `send`. Step delays and close codes go in the block of the step |
| A mutable `StreamScript`, with steps after `close` or `abort` | Each step returns a new script, and `close` or `abort` ends it. A pause between steps is `StreamScript(chunkDelay)` |
| `webSocket(p).onOpen(script).replyWebSocket()` | `webSocket(p).onOpen().reply(script)` |
| `webSocketMessage(p)...replyMessages(script)` | `webSocket(p).onMessage { }.reply(script)` |
| `seed` on OpenAI and Ollama, `topK` on Ollama, as `Int` | `Long` |
| Published functions with default arguments, and `data class` types | Overloads and plain classes |

#### TypeScript

| Was | Now |
| --- | --- |
| `verifyEvents(query, { times })` | `verifyEvents(query, times)` |
| `NaN` and `Infinity` in reply data were sent as `null`; a status outside 200-599 and fractional counts were registered | They fail in the client |
| `MokksyClient` | `Mokksy` (`Mokksy.start()` is new). `scope()` returns a `MokksyScope`, which has no `scope()` |
| Synchronous `close()`, `[Symbol.dispose]` | `close()` returns a promise: `await` it or use `await using`. It removes the stubs and requests of a `scope()`, and sends `SIGKILL` to a server that has not exited after 5 s |
| `openaiChat()`, `openaiResponses()`, `openaiEmbeddings()`, `openaiModeration()` | `openai.chat()`, `openai.responses()`, `openai.embeddings()`, `openai.moderations()` |
| `anthropicMessages()` | `anthropic.messages()` |
| `ollamaChat()`, `ollamaGenerate()`, `ollamaEmbed()` | `ollama.chat()`, `ollama.generate()`, `ollama.embed()` |
| `gemini(model, apiVersion, {project, location})` | `gemini.generateContent(apiVersion).model(model)`, or `gemini.vertex(project, location).generateContent(apiVersion).model(model)` |
| `geminiEmbed(model)` | `gemini.embedContent().model(model)` |
| `replyTokenCount(n[, cached])` | `gemini.countTokens().model(model).reply(n[, cached])` |
| `geminiPath`, or a subclass that overrides `gemini(..)` | Override `get gemini()` with a subclass of `Gemini` |
| `matchEquals(p, v)`, `matchContains(p, s)`, `matchNear(p, x)` on stubs and `EventQuery` | `body(p, v)`, `body(p, Match.contains(s))`, `body(p, Match.near(x))`; `null` is rejected |
| Builder `delay`, `delayBetweenChunks`, `toolCall`, `finishReason`, `messageId`, `usage`, `part`, `safetyRating`, `category`, `responseId` | Fields of the reply: `delayMs`, `chunkDelayMs`, `toolCall` (one call or a non-empty list), `finishReason`, `messageId`, `usage`, `part`, `safetyRating`, `category`, `responseId` |
| `replyToolCalls()` | `reply({ toolCall })` or `replyStream([], { toolCall })` |
| `replyParts()` | `reply({ part })` |
| `replyBlocked(r)`, `replyBlockedStream(r)` | `reply({ blockReason: r })`, `replyStream([], { blockReason: r })`; a `blockReason` goes with no content |
| `replyFlagged(f)` | `openai.moderations().reply({ flagged: f })` |
| `replyError(status, body, contentType)` | `replyError(status, { message, type?, retryAfterMs? })`; MCP, A2A, stream, HTTP and WebSocket stubs take `{ message }` or `{ json }` |
| `StreamScript.chunk`, `chunkBytes`, `delay` | `send`, `sendBytes`, `delayMs`. A negative or fractional delay fails in the client |
| A mutable `StreamScript`, with steps after `close` or `abort` | Each step returns a new script, and `close` or `abort` ends it. A pause between steps is `new StreamScript({ chunkDelayMs })` |
| `LiveStream.chunk(data, event)` | `send(data, { event })` |
| `webSocket(p).onOpen(script).replyWebSocket()` | `webSocket(p).onOpen().reply(script)` |
| `webSocketMessage(p)...replyMessages(script)` | `webSocket(p).onMessage()...reply(script)` |
| `verify({ times: n })` | `verify(n)` |
| A subclass of `Stub` that calls `reply(..)`, `addToolCall`, `toolCallFields`, `requireToolCalls` or sets `errorPriority` | Register with `answer(kind, fields, route)`; take `replyError` from `PlainStub` or `ProviderStub` |
| A subclass whose builder methods set `#private` fields | Keep them in ordinary properties and change them through `copy`: builder methods return copies |

#### Python

| Was | Now |
| --- | --- |
| A delay with a fraction of a millisecond was truncated | `ValueError` |
| `MokksyClient`, `MokksyServer` (`MokksyServer.start()`) | `Mokksy` (`Mokksy.start()`) |
| `scope()` and the pytest `mokksy` fixture give a `MokksyClient` | A `MokksyScope`, which has no `scope()` |
| `stub(method, path)`, `Method` | `get`, `post`, `put`, `patch`, `delete`, `head` or `options(path)` |
| `reply_text(body, content_type=..)` | `reply_text(text)`, or `reply(body=.., headers={"content-type": ..})` |
| `match_equals(p, v)`, `match_contains(p, s)`, `match_near(p, x)` on stubs and `EventQuery` | `body(p, v)`, `body(p, Match.contains(s))`, `body(p, Match.near(x))`; `None` is rejected |
| `openai.moderation()` | `openai.moderations()` |
| `gemini.generate(model, api_version=..)`, `gemini.embed(model, api_version=..)` | `gemini.generate_content(api_version=..).model(model)`, `gemini.embed_content(api_version=..).model(model)` |
| `reply_token_count(n, cached=..)` | `gemini.count_tokens().model(model).reply(n, cached=..)` |
| Builder `delay`, `delay_between_chunks`, `tool_call`, `finish_reason`, `usage`, `part`, `safety_rating`, `category`, `response_id` | Keyword arguments of the reply: `delay`, `chunk_delay`, `tool_call` (a `ToolCall` or a tuple), `finish_reason`, `usage`, `part`, `safety_rating` (`SafetyRating`), `category` (`ModerationCategory`), `response_id` |
| `reply_tool_calls()` | `reply(tool_call=..)` or `reply_stream([], tool_call=..)` |
| `reply_parts()` | `reply(part=..)` |
| `reply_blocked(r)`, `reply_blocked_stream(r)` | `reply(block_reason=r)`, `reply_stream([], block_reason=r)` |
| `reply_flagged(f)` | `openai.moderations().reply(flagged=f)` |
| `reply_error(status, body, content_type)` | `reply_error(status, message=.., type=.., retry_after=..)`; MCP, A2A, stream, HTTP and WebSocket stubs take `message=` or `json=` |
| `StreamScript.chunk`, `chunk_bytes`; `LiveStream.chunk` | `send`, `send_bytes`; `send` |
| A mutable `StreamScript`, with steps after `close` or `abort` | Each step returns a new script, and `close` or `abort` ends it. A pause between steps is `StreamScript(chunk_delay=..)` |
| `web_socket(p).on_open(script).reply_web_socket()` | `web_socket(p).on_open().reply(script)` |
| `web_socket_message(p)...reply_messages(script)` | `web_socket(p).on_message()...reply(script)` |

### Added

- **Server-sent events.** The kinds `sse` and `sse.live`, and `sse(path)` in all four clients for any HTTP method, with
  `event`, `id` and `retry` fields and comments.
- **Raw steps.** `sendRaw` on scripts and live streams writes bytes outside the framing, to break the protocol.
- **Typed stubs.** `replyLive` returns a `LiveStub` that hands out its own connections, one at a time.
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
  and `awaitConnection` for live commands. The journal records opens, text and binary messages, and closes.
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
