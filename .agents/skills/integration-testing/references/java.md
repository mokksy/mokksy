# Java integration tests

- Use JUnit 6 and AssertJ. Reuse the suite's server fixture and use try-with-resources for `mokksy.scope()`. Configure the provider SDK with `scope.baseUrl()` and verify the scoped journal before leaving the block.
- Use JUnit parameterized tests for equivalent SDK cases. Keep an existing timeout on tests that exercise stalled I/O or startup failure. Use Mockito for collaborators outside the HTTP boundary.
- Prefer the native provider SDK. Give it a test credential and configure retries explicitly when request counts matter. Use the official SDK's exception type and status where the test covers an HTTP error.
- Keep process-failure and launcher cases in the launcher tests. Reuse the existing `@TempDir` and child-process fixtures for those cases.

Examples in this repository. [Scope and stalled response tests](../../../../jvm/mokksy-client/src/test/java/dev/mokksy/client/ScopeTest.java) · [Launcher tests](../../../../jvm/mokksy-client/src/test/java/dev/mokksy/client/LocalServerTest.java)
