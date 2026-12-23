# Changelog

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
