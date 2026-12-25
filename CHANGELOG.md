# Changelog

## Unreleased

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
