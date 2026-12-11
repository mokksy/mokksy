# Legacy test inventory

## Conformance suite (guardrails)

`jvm/conformance/` runs against the Rust `mokksy` (`cd jvm && ./gradlew :conformance:test`, part of `make all`):

- **Legacy suites, unmodified** (OpenAI, Anthropic, Ollama): official SDKs, LangChain4j, Spring AI, Java. A thin shim
  (`jvm/conformance/src/test/.../Mock*.kt`) maps the old `MockOpenai`/`MockAnthropic`/`MockOllama` DSL onto the control clients.
  The only edit is dropping the always-true `requestMatches(beOfType(...))` call.
- **Gemini (genai SDK and LangChain4j)**: `dev.mokksy.gemini.conformance`. Vertex/Spring AI stay dropped (deprecated SDK).
- **A2A 1.0.0** (`dev.mokksy.a2a.conformance`): real `a2a-client` against the stubs; assertions compare whole
  responses and event lists, not single fields. The 0.3.0 originals cannot pass unchanged and are replaced.

Typed request predicates (`requestMatchesPredicate`) cannot cross the process boundary. The shim resolves the `stream` flag
by probing and **fails the test** when a predicate constrains anything else, instead of silently widening the stub.

The admin API is specified in `rust/crates/mokksy-client/openapi.yaml`; the server uses the generated types and
`rust/crates/mokksy/tests/admin_conformance.rs` drives it through the generated client.

The table below maps the earlier ported replacements.

Maps each legacy JVM suite to its replacement that runs against the Rust `mokksy`.
Replacements live in `jvm/mokksy-client-kotlin/src/jvmTest` (Kotlin DSL) or `jvm/mokksy-client/src/test` (Java client).

| Legacy suite | Replacement | Status |
|---|---|---|
| openai `official/completions/*` | `OpenaiChatTest` | ported |
| openai `official/embeddings/*` | `EmbeddingsTest`, `EmbeddingsNegativeTest` | ported |
| openai `official/moderations/*` | `ModerationTest` | ported |
| openai `official/responses/*` (4) | `responses/*` | ported |
| openai `lc4j/*`, `springai/*` | `smoke/OpenaiLc4jSmokeTest`, `smoke/OpenaiSpringAiSmokeTest` | ported (smoke level) |
| openai `MockOpenaiJavaTest` | `JavaClientTest` | ported |
| anthropic `official/*` | `anthropic/*` | ported |
| anthropic `lc4j/*` | `smoke/AnthropicLc4jSmokeTest` | ported (smoke level); Java error test in `AnthropicErrorsTest` |
| anthropic `AnthropicAiMatchersTest` | covered by Rust matcher unit tests | n/a |
| gemini `gemini/*` (4) | `conformance` `dev.mokksy.gemini.conformance` | ported |
| gemini `lc4j/*` | `conformance` `GeminiLc4jSmokeTest` | ported |
| gemini `springai/*`, `VertexAiFactory` | none: used the deprecated Vertex AI SDK | dropped |
| gemini `MockGeminiJava*Test` | `AdkTest`, `JavaClientTest` | partly covered |
| ollama `ktor/*` | `OllamaTest` (Java) | chat, generate and embed covered |
| ollama `lc4j/*`, `springai/*` | `smoke/OllamaSmokeTest` | ported (smoke level) |
| a2a-client `*Test.kt` (8) | `a2a/*` | rewritten for A2A 1.0.0 |
| a2a-client `SendMessageStreamingJavaTest` | `A2ATest` (Java) | covered |
| a2a `adk/AdkTest` | `jvm/mokksy-client` `AdkTest` | ported |
| a2a `TaskNotificationHistoryTest` | server journal (`/__mokksy/requests`) | n/a: the Rust server records requests itself |
| a2a authenticated extended card | `a2a/ExtendedCardTest` | ported |
| a2a push-notification receiving (server POSTs to a webhook) | none | dropped: the Rust server does not initiate callbacks |
| mokksy core/server unit tests | `rust/crates/*` unit tests | replaced |

The Rust server is version-agnostic for A2A. The Kotlin A2A DSL serializes the 1.0.0 models.
