# Kotlin client

Requirements for `jvm/mokksy-client-kotlin`. Written from the implementation as of 2026-12-10.
Both clients implement the [shared client contract](clients.md) and [AI-Mocks provider contract](ai-mocks.md).

## Platform

- **KT-1** MUST — Support the `jvm` and `macosArm64` targets.
- **KT-2** MUST — Not depend on the Java client.
- **KT-3** MUST — Expose every admin API call as `suspend`; `close()` and the JVM `start()` block instead.

## Start and connect

- **KT-10** MUST — On the JVM, `MokksyServer.start()` launches a local server, finding the binary as in JAVA-11.
- **KT-11** MUST — `connect(url)` works on every target, checks health with a 5 s timeout and throws `IllegalStateException` when the check fails.
- **KT-12** MUST — Release the HTTP client when `connect` fails or is cancelled.
- **KT-13** MUST — `close()` releases the HTTP client and stops a server this client started, leaving a remote one running.
- **KT-14** MUST — Time out an admin call after 30 s.

## DSL

- **KT-30** MUST — Offer `responds`, `respondsStream` and `respondsError` blocks that register the stub.
- **KT-31** MUST — Start a reply block with the delays already set on the builder; a value assigned in the block, zero included, overrides them. The agent card block, which has no builder, starts at zero.
- **KT-32** MUST — Collect a `responseFlow` completely at registration.
- **KT-33** MUST — Throw `IllegalArgumentException` when an Ollama reply block sets `finishReason` or `messageId`.
- **KT-34** MUST — In a request spec block, let the last assignment of a property win.

## A2A DSL

- **KT-40** MUST — Provide typed A2A 1.0.0 replies for sending and streaming messages, getting, cancelling and subscribing to tasks, push notification configs, and agent cards.
- **KT-41** MUST — Root each `A2aMock` at a unique path unless one is given.
- **KT-42** MUST — Limit `A2aMock.verifyNoUnexpectedRequests()` to requests under its path.
- **KT-43** MUST — Reply with a JSON-RPC error when the block sets `error`.
- **KT-44** MUST — Throw `IllegalArgumentException` when a reply block lacks its required result, flow or card.

## Scopes

- **KT-71** MUST — `withScope` removes the scope's stubs and requests when its block ends, fails or is cancelled.

## Streams

- **KT-82** MUST — `awaitLiveStream` throws `IllegalStateException` after `timeout`, measured in real time even under a test dispatcher.
