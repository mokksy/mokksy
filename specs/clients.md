# Shared Java and Kotlin client contract

These requirements apply to both public clients. Kotlin also supports them on macOS ARM64. The [server contract](mokksy.md) defines matching and wire behavior.

## Start and connect

- **CLIENT-10** MUST — `connect(url)` checks health with a 5 s timeout and throws `IllegalStateException` when the check fails.
- **CLIENT-11** MUST — `close()` stops a server this client started and leaves a connected remote server running.

## HTTP stubs

- **CLIENT-26** MUST — Offer `stub(method, path)` for GET, POST, PUT, PATCH, DELETE, HEAD and OPTIONS. Support a 200 text reply, a status-only reply, and a body reply with a content type and optional headers (SRV-72, SRV-73). Body replies require a status that permits content. Raw registration remains available for deliberately malformed payloads.
- **CLIENT-21** MUST — Expose `header`, `bodyContains`, `once` and `delay` on HTTP, stream and provider builders. `matchEquals` takes a JSON literal, `matchContains` searches selected scalar leaves and `matchNear` compares numbers.
- **CLIENT-22** MUST — `register(json)` sends a raw stub, returns its id, and throws `IllegalStateException` with the server's answer when rejected.
- **CLIENT-23** MUST — `replyError` replies with the given status, body and content type.

## Registration and verification

- **CLIENT-30** MUST — Return a `RegisteredStub` from every builder `reply*` method and Kotlin DSL reply block.
- **CLIENT-31** MUST — `matchCount()` and `requests()` cover only the requests that stub served.
- **CLIENT-32** MUST — `remove()` and `removeStub(id)` return `false` when the stub is already gone.
- **CLIENT-33** MUST — Remove a stub whose id contains URL-reserved or non-ASCII characters.
- **CLIENT-34** MUST — The TypeScript client's `RegisteredStub.verify(times)` counts through the request journal (so a consumed `once` stub still counts) and throws `AssertionError` (with actual and expected counts) when the count differs. Its message lists the unmatched requests whose closest stub was this one (SRV-143), with method, path and failed conditions, or says that none came close.
- **CLIENT-35** MUST — The TypeScript client's journal reads return typed requests (`method`, `path`, `headers`, `query`, `scope`, `matchedStub`, `closestStub`, `receivedAtMs`) whose `body()` returns the parsed body and whose `body(pointer)` resolves an RFC 6901 JSON pointer into it, yielding nothing for an absent path, an invalid escape or an array member that is not a plain index.
- **CLIENT-36** MUST — TypeScript provider builders match float sampling parameters (`temperature`, `topP`, and Gemini `topK`) with `matchNear` and integer ones (`seed`, `maxTokens`, Ollama and Anthropic `topK`) with `matchEquals`, and offer only parameters the provider's API has (no `seed` on Anthropic, no `topK` on OpenAI). Where the API has a `stream` flag, `replyText` and `replyStream` stubs for one request never collide: each matches the flag, counting an absent flag as the API's default, and `replyError` has `priority` 1 so it still beats a reply of equal specificity.
- **CLIENT-40** MUST — `verifyNoUnexpectedRequests()` throws `AssertionError` listing the unmatched requests, if any.
- **CLIENT-41** MUST — `verifyNoUnmatchedStubs()` throws `AssertionError` when a registered stub has not matched since the journal was cleared.
- **CLIENT-42** MUST — `reset()` removes stubs and requests, and throws `IllegalStateException` when the server refuses.

## Scopes

- **CLIENT-50** MUST — `scope()` returns a client whose `baseUrl()` and admin calls are limited to a new, unique scope (SRV-100, SRV-103).
- **CLIENT-51** MUST — Closing a scope removes its stubs and requests and leaves the server running.
- **CLIENT-64** MUST — The TypeScript package ships compiled JavaScript and type declarations (`dist/`), so the installed tarball imports from plain Node 22.18+ outside the workspace.

## Scripted and live streams

- **CLIENT-60** MUST — `replyScript` sends the chunks, errors and aborts of a `StreamScript` with their delays.
- **CLIENT-61** MUST — `awaitLiveStream(path, timeout)` returns a handle once a stream is open on `path`.
- **CLIENT-62** MUST — `awaitLiveStream(path, timeout)` throws `IllegalStateException` after `timeout`.
- **CLIENT-63** MUST — `LiveStream` sends `chunk`, `error`, `close` and `abort`, and throws `IllegalStateException` when the server rejects the command.

## Former requirement IDs

The generated language specifications used separate IDs for these shared requirements.

| Current | Former Java | Former Kotlin |
| --- | --- | --- |
| CLIENT-10 | JAVA-15 | — |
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
| CLIENT-63 | JAVA-63 | KT-83 |
