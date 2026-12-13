---
name: integration-testing
description: Write or review parallel-safe Mokksy and AI-Mocks integration tests. Use for shared mock servers, per-test scopes, provider SDK conformance, and HTTP or streaming behavior.
metadata:
  author: mokksy
  version: "2.0"
---

# Mokksy integration testing

Read [AGENTS.md](../../../AGENTS.md) and the requirements for the behavior under test. Open only the references for the languages used in the task.

- [Kotlin](references/kotlin.md) for coroutine tests, Kotlin Multiplatform, Kotest, LangChain4j and Spring AI.
- [Java](references/java.md) for JUnit and JVM client lifecycle and provider tests.
- [TypeScript](references/typescript.md) for Node tests and native provider SDKs.
- [Python](references/python.md) for the planned Python client, pytest fixtures and conformance.
- [Rust](references/rust.md) for server-side HTTP, streaming and admin conformance.

## Share the server and isolate each test

For client suites, follow CLIENT-12. Let the shared fixture connect to the server at `MOKKSY_URL` when supplied and use its local server fixture otherwise. A configured URL that fails the health check is a setup error. Limit cleanup on a caller-managed server to the test's scope. For a local launch, apply CLIENT-13. An explicit binary argument takes precedence over `MOKKSY_BIN`, and the environment override takes precedence over default executable lookup.

1. Reuse the suite's shared server fixture. Give each test its own Mokksy scope, and give the SDK the scoped URL plus any provider-specific path prefix. Register, verify and clean up through that same scope. Use a dedicated process or disposable app fixture when the test exercises startup, failure or server-wide state that a scope cannot isolate.
2. Keep registered stubs immutable. Leave the shared root free of test-specific stubs because unscoped stubs can answer scoped requests. Where a harness uses unscoped matching, put unique values in both the matcher and the request. When testing scope isolation itself, use identical matchers in different scopes and assert that they produce distinct replies.
3. Match the fields the scenario exercises. When sampling parameters are under test, set and assert the relevant values explicitly. Use case-sensitive contains matchers with text the request actually sends. Check the real SDK route when an endpoint differs from the one expected.
4. Verify while the journal is available. Register cleanup before issuing requests and clean up the test's scope and SDK resources after failures or cancellation. Keep parallel execution enabled.

## Verify the boundary under test

- Use the provider's official SDK for provider conformance. Use direct HTTP for server/admin contracts and when the scenario requires precise control of the wire.
- Assert the parsed response, stream events or SDK exception. Check the request journal when the test depends on matcher selection, call count, retries or request serialization. For intentional misses, assert the miss and its diagnostic before cleanup.
- Coordinate streaming and concurrency tests with readiness signals and bounded waits. Disable retries when asserting a single attempt. Use the normal builders for valid responses and raw registration when the scenario needs malformed input or a reply outside the typed API.
- Tag each test with the existing requirement IDs its assertions cover, using the repository's test tag convention. Check the resulting links with spec17. Start from the [client](../../../specs/clients.md), [provider](../../../specs/ai-mocks.md) and [server](../../../specs/mokksy.md) contracts.
