# Rust server integration tests

- Use the existing Tokio HTTP test helpers under `rust/crates/mokksy/tests/common` for router and wire tests. When testing the binary lifecycle, use the binary test harness so the test observes the actual process, readiness output and exit behavior.
- For scope isolation, register competing stubs against the same app. Exercise the scoped request path and scoped admin query independently. Check the affected scope and a second scope when testing removal, reset, stream lookup or journal filtering.
- Assert status, headers and parsed JSON or complete stream frames at the HTTP boundary. Use raw response bytes when framing or an intentionally malformed payload is the behavior under test. Tag Tokio integration tests with the `SRV-*` IDs their assertions cover.

Examples in this repository. [Scope tests](../../../../rust/crates/mokksy/tests/scopes.rs) · [Streaming tests](../../../../rust/crates/mokksy/tests/streaming.rs) · [Binary tests](../../../../rust/crates/mokksy/tests/binary.rs)
