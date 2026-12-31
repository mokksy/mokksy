# TypeScript integration tests

- Use `node:test` and `node:assert/strict`. Reuse the server helper for the test file and create a fresh `scope()` of its `Mokksy` handle for each case, with `await using`, or await `scope.close()` in `finally`. `close()` of the handle that `open()` returned owns process shutdown.
- Build the provider SDK against `scope.baseUrl` with the provider's expected path suffix. Await stub registration before issuing the SDK request. Use `assert.rejects` for async errors and consume the stream before checking final events or aggregate content.
- Use `RegisteredStub.verify(times)` for count and near-miss diagnostics. Assert request fields with the typed journal and `body(pointer)` when the matcher or SDK serialization is the subject.

Examples in this repository. [Server fixture](../../../../typescript/examples/mokksy.ts) · [Provider SDK examples](../../../../typescript/examples) · [Client contract tests](../../../../typescript/mokksy/test/client.test.ts)
