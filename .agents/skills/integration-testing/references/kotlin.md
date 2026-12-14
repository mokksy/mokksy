# Kotlin integration tests

- Reuse the module's server fixture. In suspending tests, wrap registration, SDK calls and verification in `server.withScope { scoped -> … }`. Cleanup runs after coroutine cancellation. Point the SDK at `scoped.baseUrl()`.
- For multiplatform tests, use the existing `testServer()` fixture. The JVM starts the binary through the shared fixture and the macOS test task supplies `MOKKSY_URL`. Use `runTest` for coroutine tests and measure external I/O deadlines in real time.
- Use `kotlin.test`, backtick test names, and Kotest infix assertions. Compare JSON structurally with Kotest JSON assertions. Use MockK for collaborators outside the provider boundary.
- When a suite differentiates requests through sampling parameters, generate the suite's per-test values in `@BeforeEach` and use the same values in the stub and SDK request. Verify optional or omitted parameters explicitly when their absence is the scenario.
- Use the provider SDK as the primary client. Add LangChain4j and Spring AI smoke coverage for the integrations in scope. Configure model names, request options and message text consistently with the stub. Inspect the scoped journal when an adapter selects a different endpoint.

Examples in this repository. [Multiplatform tests](../../../../jvm/mokksy-client-kotlin/src/commonTest/kotlin/dev/mokksy/kotlin/client/MokksyServerCommonTest.kt) · [Scope and cleanup tests](../../../../jvm/mokksy-client-kotlin/src/jvmTest/kotlin/dev/mokksy/kotlin/client/ScopeTest.kt)
