# Kotlin client

These requirements cover `jvm/mokksy-client-kotlin`. The shared client contract applies on both Kotlin targets, including remote connections under CLIENT-10. [Shared client contract](clients.md) · [AI-Mocks provider contract](ai-mocks.md)

## Platform

- **KT-1** MUST — Support the `jvm` and `macosArm64` targets. (manual)
- **KT-2** MUST — Not depend on the Java client. (manual)
- **KT-3** MUST — Expose every admin API call as `suspend`; `close()` and the JVM `start()` block instead. (manual)

## Start and connect

- **KT-10** MUST — On the JVM, `MokksyServer.start()` launches a local server, finding the binary as in JAVA-11.
- **KT-12** MUST — Release the HTTP client when `connect` fails or is cancelled. (manual)
- **KT-13** MUST — `close()` also releases the HTTP client (CLIENT-11).
- **KT-14** MUST — Time out an admin call after 10 s. (manual)

## DSL

- **KT-30** MUST — Offer `responds`, `respondsStream` and `respondsError` blocks that register the stub.
- **KT-31** MUST — Start a reply block with the delays already set on the builder; a value assigned in the block, zero included, overrides them. The agent card block, which has no builder, starts at zero.
- **KT-32** MUST — Collect a `responseFlow` completely at registration.
- **KT-33** MUST — Throw `IllegalArgumentException` when an Ollama reply block sets `finishReason` or `messageId`.
- **KT-34** MUST — In a request spec block, let the last assignment of a property win.

- **KT-84** MUST — Set matchers only inside a stub's block, and narrow a shared prefix with `prefix { }`, which returns a new builder; there is no parallel fluent form. (later)

## A2A DSL

- **KT-40** MUST — Provide typed A2A 1.0.0 replies for sending and streaming messages, getting, cancelling and subscribing to tasks, push notification configs, and agent cards.
- **KT-41** MUST — Root each `A2aMock` at a unique path unless one is given.
- **KT-42** MUST — Limit `A2aMock.verifyNoUnexpectedRequests()` to requests under its path; dropped unmatched entries (SRV-150) fail it whatever their path.
- **KT-43** MUST — Reply with a JSON-RPC error when the block sets `error`.
- **KT-44** MUST — Throw `IllegalArgumentException` when a reply block lacks its required result, flow or card.

## Scopes

- **KT-71** MUST — `withScope` removes the scope's stubs and requests when its block ends, fails or is cancelled. `close()` of a scope blocks until cleanup finishes.

## Streams

- **KT-82** MUST — Measure the CLIENT-62 timeout in real time, even under a test dispatcher.
