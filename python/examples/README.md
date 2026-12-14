# SDK conformance examples

Each `test_*.py` drives the official SDK of a provider or protocol against the shared Mokksy server (PY-70).

The tests need the built `mokksy` binary: `cargo build` in `rust/`, or point `MOKKSY_BIN` at it
(e.g. `MOKKSY_BIN=rust/target/debug/mokksy`).

```shell
cd python && uv run --group examples pytest examples tests -n 2
make py-typecheck   # uv run --group examples pyright; plain `uv run pyright` lacks the SDK packages
```

The SDKs live in the opt-in `examples` dependency group, so every `uv run` that touches `examples` needs `--group examples`.

## OpenAI, Anthropic, Gemini and Ollama

Differences forced by the SDKs:

- `anthropic` 2.x dropped the typed `temperature` parameter, so the test sends it via `extra_body`.
- `google-genai` does not wrap read timeouts; a slow reply surfaces as `httpx2.TimeoutException` (the SDK's own HTTP client).
- `ollama` always sends `stream`, so the omitted-`stream` case uses a raw `httpx` request; its client timeout is raised as `httpx.TimeoutException`.

## MCP and A2A conformance

| Suite | SDK | Version | Protocol | Skipped scenarios |
| --- | --- | --- | --- | --- |
| `test_mcp.py` | `mcp` | 2.3.0 | handshake (`mode="legacy"`), protocol 2025-06-18 stubbed | none |
| `test_a2a.py` | `a2a-sdk` | 1.4.0 | A2A 1.0.0 (`SendMessage`, `SendStreamingMessage`, `GetTask`, ... verified by the journal) | none |

There is no conformance gap: every scenario of `typescript/examples/{mcp,a2a}.test.ts` is translated.

Differences forced by the SDKs:

- `mcp` 2.x connects with `mode="auto"` by default, which probes `server/discover`; the tests pin `mode="legacy"` so the stubbed `initialize` handshake is used.
- `mcp` lists the tools after a successful `tools/call` to find the output schema, so those tests stub `tools/list` too.
- `Client.send_ping()` is deprecated (removed in protocol 2026-07-28) but is the only legacy ping; the test expects its warning.
- `mcp` reports an HTTP 500 as `MCPError(-32603)` (the TypeScript SDK throws `StreamableHTTPError`) and invalid structured output as `RuntimeError` (TypeScript: `McpError` InvalidParams).
- `a2a-sdk` streams (`SendStreamingMessage`) whenever the card and `ClientConfig.streaming` allow it; unary `SendMessage` tests set `streaming=False`.
- The async SDK clients run inside `asyncio.run` with a hard bound (`_helpers.run_bounded`); the tests stay synchronous.
