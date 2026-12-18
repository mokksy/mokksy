# @mokksy/mokksy

Start the [Mokksy](https://mokksy.dev) mock server and register stubs for OpenAI, Anthropic, Gemini, Ollama, MCP and
A2A from tests. Requires Node 22.18+. Release packages include the Mokksy binary for supported platforms.

`await MokksyClient.open()` connects to `MOKKSY_URL` or launches a local server with `MOKKSY_BIN` or
the bundled binary, then `mokksy` on `PATH`. Pass `{ url, binary }` to override those settings. Closing the client stops only a server it started.

See the [TypeScript guide](https://github.com/mokksy/mokksy/tree/main/typescript#readme) for usage.
