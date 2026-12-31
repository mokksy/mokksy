# Mokksy: mock server for LLM, agent and HTTP API tests

[![Documentation](https://img.shields.io/badge/docs-mokksy.dev-blue)](https://mokksy.dev/)
[![Build](https://github.com/mokksy/mokksy/actions/workflows/build.yml/badge.svg?branch=main)](https://github.com/mokksy/mokksy/actions/workflows/build.yml)
[![codecov](https://codecov.io/github/mokksy/mokksy/graph/badge.svg?token=449G80QY5S)](https://codecov.io/github/mokksy/mokksy)
[![Ask DeepWiki](https://deepwiki.com/badge.svg)](https://deepwiki.com/mokksy/mokksy)
![Node](https://img.shields.io/badge/Node-22.18+-%23339933.svg?logo=nodedotjs&logoColor=white)
![Python](https://img.shields.io/badge/Python-3.13+-%233776AB.svg?logo=python&logoColor=white)
![Java](https://img.shields.io/badge/JVM-17+-%23ED8B00.svg)
![Kotlin](https://img.shields.io/badge/Kotlin-2.4-%237F52FF.svg?logo=kotlin&logoColor=white)

<img src="docs/mokksy-mascot-256.png" alt="Mokksy mascot" width="200" align="right">

**Mokksy** is a local mock server for integration tests of code that calls **OpenAI, Anthropic, Google Gemini,
Ollama, MCP and A2A** APIs, or any other HTTP API. Your code keeps using its real SDK (the official OpenAI client,
LangChain4j, Spring AI and so on). It just points at Mokksy instead of the provider, and gets back the responses
you stubbed, including true **SSE and NDJSON streaming**, tool calls, delays and errors.

- **No API keys, no token bills, no flaky network:** tests are fast and deterministic, locally and in CI.
- **Real wire format:** streams are sent chunk by chunk, so you test what your client actually parses.
- **Any language:** clients for Java, Kotlin, TypeScript and Python, and a plain HTTP admin API for everything else.
- **Failure paths:** stub HTTP errors, slow chunks, broken streams and dropped connections.

📖 **Documentation: [mokksy.dev](https://mokksy.dev/)** ·
[Quick start](https://mokksy.dev/docs/mokksy/quick-start/) ·
[LLM and agent APIs](https://mokksy.dev/docs/ai/) ·
[Framework integrations](https://mokksy.dev/docs/integrations/) ·
[Mokksy vs WireMock](https://mokksy.dev/docs/compare/wiremock/)

> AI agents: read [mokksy.dev/llms.txt](https://mokksy.dev/llms.txt).

## Install

Add the client as a test dependency. The client package already contains the server for Linux (x86_64, aarch64),
macOS (aarch64) and Windows (x86_64), so there is nothing else to install.

| Language   | Install                                                                 | Needs        |
|------------|-------------------------------------------------------------------------|--------------|
| TypeScript | `npm install --save-dev @mokksy/mokksy`                                 | Node 22.18+  |
| Python     | `pip install mokksy` (with a pytest plugin)                             | Python 3.13+ |
| Java       | Maven `dev.mokksy:mokksy` (scope `test`)                                | Java 17+     |
| Kotlin     | `testImplementation("dev.mokksy:mokksy-kotlin:$mokksyVersion")`         | Java 17+     |

To run the server on its own, for other languages or for sharing one server between services:

```shell
docker run --rm --init -p 127.0.0.1:4242:4242 mokksy/mokksy:<version>
# or
brew tap mokksy/mokksy https://github.com/mokksy/mokksy && brew install mokksy
```

Binaries for each platform are also on the [Releases](https://github.com/mokksy/mokksy/releases) page. See
[Docker](https://mokksy.dev/docs/mokksy/docker/) and [Server](https://mokksy.dev/docs/mokksy/server/).

In GitHub Actions, use [Setup Mokksy on GitHub Marketplace](https://github.com/marketplace/actions/setup-mokksy)
to install the binary and start it for the job:

```yaml
- uses: mokksy/setup-mokksy@v1
  with:
    start-server: true
```

See the [GitHub Actions guide](https://mokksy.dev/docs/mokksy/github-actions/) for a workflow that loads stubs and checks a response.

## First test

Start Mokksy, stub a reply, and point the provider SDK at the server URL:

**Java**

```java
try (var mokksy = MokksyServer.start()) {
    mokksy.openai().chat()
        .model("gpt-6-luna")
        .userMessageContains("hello")
        .replyText("Hi there");
    // point the official OpenAI SDK at mokksy.baseUrl() + "/v1"
}
```

**Kotlin**

```kotlin
MokksyServer.start().use { mokksy -> // JVM; in common code, MokksyServer.connect(url)
    mokksy.openai().chat().model("gpt-6-luna").userMessageContains("stream me") respondsStream {
        chunks = listOf("All", " we", " need")
        delayBetweenChunks = 10.milliseconds
    }
    // point the OpenAI SDK at mokksy.baseUrl() + "/v1"
}
```

**TypeScript**

```ts
import { MokksyClient, MokksyServer } from "@mokksy/mokksy";

const server = await MokksyServer.start();
const mokksy = new MokksyClient(server.baseUrl);
await mokksy.openaiChat()
  .model("gpt-6-luna")
  .userMessageContains("hello")
  .replyText("Hi there");
// point the OpenAI SDK at server.baseUrl + "/v1"
await server.close();
```

**Python**

```python
from mokksy import MokksyServer

with MokksyServer.start() as mokksy:
    mokksy.openai.chat().model("gpt-6-luna").user_message_contains("hello").reply_text("Hi there")
    # point the OpenAI SDK at mokksy.base_url + "/v1"
```

In pytest, the `mokksy` fixture gives each test its own scope of a shared server.

Every `reply*` call returns the stub, so you can check what it received with `verify(...)` and `requests()`.
The OpenAI, Anthropic, Gemini and Ollama builders use the same method names in every client (Python uses snake_case).

The full walkthrough is in the [quick start](https://mokksy.dev/docs/mokksy/quick-start/).

## Supported APIs

| Feature             | [OpenAI](https://mokksy.dev/docs/ai/openai/) | [Anthropic](https://mokksy.dev/docs/ai/anthropic/) | [Gemini](https://mokksy.dev/docs/ai/gemini/) | [Ollama](https://mokksy.dev/docs/ai/ollama/) | [A2A](https://mokksy.dev/docs/ai/a2a/) | [MCP](https://mokksy.dev/docs/ai/mcp/) |
|---------------------|--------------------------|-----------|--------------------------|----------|---------------------------|----------------------|
| **Chat / messages** | ✅                        | ✅         | ✅                        | ✅        | ✅ any JSON-RPC method     | ✅ results and errors |
| **Streaming**       | ✅ SSE                    | ✅ SSE     | ✅ SSE                    | ✅ NDJSON | ✅ SSE events              | ✅ SSE `message`      |
| **Tool calls**      | ✅                        | ✅         | ✅                        | ✅        | -                         | `tools/call`         |
| **Embeddings**      | ✅                        | -         | ✅                        | ✅        | -                         | -                    |
| **Other**           | Responses API, moderation | -         | Vertex AI, `countTokens` | Generate | Agent card                | -                    |

To mock a provider's error, register a stub with the reply kind `openai.error`, `anthropic.error`, `gemini.error` or
`ollama.error`: the server builds the body the official SDK expects from `status`, `message` and, except for Ollama,
an optional `type`, as in `{"kind": "openai.error", "status": 429, "message": "Slow down"}`.

Any other HTTP API works too: [plain stubs](https://mokksy.dev/docs/mokksy/stubbing/),
[request matching](https://mokksy.dev/docs/mokksy/request-matching/),
[SSE and scripted or live streams](https://mokksy.dev/docs/mokksy/streaming/),
[failure simulation](https://mokksy.dev/docs/mokksy/failure-simulation/),
[multipart uploads](https://mokksy.dev/docs/mokksy/multipart/),
[request verification](https://mokksy.dev/docs/mokksy/verification/) and
[YAML stub files](https://mokksy.dev/docs/mokksy/file-config/).

## Webhooks

A stub can call your application back after it matches, as a payment provider would:

```json
{"path": "/payments", "reply": {"kind": "raw", "status": 202},
 "then": [{"action": "webhook", "url": "http://127.0.0.1:9000/hook", "headers": {"x-sig": "abc"},
           "data": {"status": "paid"}, "delayMs": 200}]}
```

The webhook is sent `reply.delayMs` plus `delayMs` after the request, even if the client has gone. `method`
defaults to `POST`; the body is `data` or `dataBase64`, as in a stream step. Each delivery records a `webhook` and a
`webhookReply` event (with `status` or `error`), which `EventQuery.any()` includes. Removing the stub or resetting
its scope cancels what is still pending; a webhook that was already being sent gets a reply event with the error
`cancelled`. A consumed `once` stub is already gone: removing it returns `404` and cancels nothing, but
`DELETE /__mokksy/stubs` or a reset does cancel its webhooks.

Only `http` URLs on loopback hosts are accepted. List other host names, without ports and comma-separated, in
`MOKKSY_WEBHOOK_HOSTS` (`*` allows all). Redirects and proxies are not used, and a delivery is given up after 10
seconds. The `content-length` and `transfer-encoding` headers are refused. A webhook aimed at its own stub loops
forever.

## WebSockets

A `websocket` stub accepts the upgrade and plays its `open` steps. A plain request gets `426`, but still counts as a
match, so it uses up a `once` stub:

```json
{"path": "/realtime", "reply": {"kind": "websocket", "open": [
  {"action": "send", "data": {"type": "session.created"}},
  {"action": "send", "dataBase64": "AAEC", "delayMs": 50},
  {"action": "close", "code": 1000, "reason": "done"}]}}
```

`data` is sent as a text frame and `dataBase64` as a binary one. `close` (`code` and `reason` optional) and `abort`
end the connection; without them it stays open for `send`, `close` and `abort` commands on
`POST /__mokksy/streams/{id}/commands` (or a WebSocket on `/__mokksy/streams/{id}/ws`), with the id from
`x-mokksy-stream-id`; each takes effect after the script that is playing. At most
10000 commands, with payloads of 16 times `MOKKSY_MAX_BODY_BYTES`, wait for one connection (live HTTP streams too); more get
`429`, or an `error` message on the WebSocket. `reply.headers` go on the `101`, for
example `sec-websocket-protocol`. The `open`, `sent` and `close` events of a connection are queried with
`{"stream": "<id>"}`. `sent` is recorded once the write succeeds (handed to the socket, not
necessarily read), so your client may get a message just before the event is visible, and the `received` event of its
answer may come first: await `sent` instead of querying once. A message over `MOKKSY_MAX_BODY_BYTES` closes the socket with `1009`; a reset or stub removal
with `1001`.

A `websocketMessage` stub answers messages. Each message is matched like a request: the handshake's method, path,
headers, query and scope, with the message as body, so matchers, `priority` and `once` work as usual. The winner's
`steps` are played on that socket, one reply after another:

```json
{"path": "/realtime", "match": [{"path": "/type", "equals": "response.create"}],
 "reply": {"kind": "websocketMessage", "steps": [{"action": "send", "data": {"type": "response.done"}}]}}
```

HTTP requests never match these stubs. A matched message counts in the stub's `matchCount`; every message is a
`received` event, and one that no stub matches gets no reply; `verifyNoUnexpectedMessages()` fails on those
(`GET /__mokksy/unmatched/messages`). More than 32 replies waiting, ones without steps included, closes the
socket with `1008`.

The Java, Kotlin, TypeScript and Python clients register these stubs and drive an open socket (Java shown):

```java
mokksy.webSocket("/realtime")
    .onOpen(new StreamScript().chunk("{\"type\":\"session.created\"}"))
    .replyWebSocket();
var reply = mokksy.webSocketMessage("/realtime")
    .matchEquals("/type", "\"response.create\"")
    .replyMessages(new StreamScript().chunk("{\"type\":\"response.done\"}"));
// ...the code under test connects and sends a message...
var connection = mokksy.awaitWebSocket("/realtime", Duration.ofSeconds(5));
connection.awaitMessage().body("/type"); // "response.create"; binary() is false for a text frame
reply.verify(1);
connection.close(1000, "done");
```

## Events

Use `awaitMessageEvent()` (Python `await_message_event()`) to read a WebSocket message with its stream and exchange IDs.
It shares the cursor with `awaitMessage()`.

Every request, reply, WebSocket message and webhook is an event in one journal, with one order. All four clients can
wait for events of different kinds in order (Java shown):

```java
var events = mokksy.awaitOrder(Duration.ofSeconds(5),
    EventQuery.request("/payments"),
    EventQuery.webhook(),
    EventQuery.webhookReply().status(200));
```

Other events may come between. A `response` means the reply was handed to the HTTP library, not that the client got
it. Reply bodies and stream `chunk`s are kept only with `recordResponse(true)` on the stub or
`MOKKSY_JOURNAL_RESPONSES=true` on the server.

## How it works

The mock engine is one standalone Rust binary, `mokksy`. Your SDK sends requests to its mock endpoints. Your test
registers stubs and reads the request journal through the admin API under `/__mokksy/*`, either directly or through
one of the clients. Matching, streaming, delays and the journal all live in the server, so every language behaves
the same.

The admin API is described by an OpenAPI 3 document:
[`openapi.yaml`](rust/crates/mokksy-client/openapi.yaml), served by the running server at
`GET /__mokksy/openapi.yaml` and published at
<https://mokksy.github.io/mokksy/api/mokksy.oas3.yaml>. The admin API has **no authentication**, so keep a shared
server on a trusted network. Anyone with admin access can read complete request bodies, including binary uploads.

## Repository layout

| Path                                                 | What it is                                                                 |
|------------------------------------------------------|----------------------------------------------------------------------------|
| [`rust/`](rust/)                                     | Cargo workspace: the `mokksy` server, `mokksy-core` engine, provider crates |
| [`jvm/mokksy-client`](jvm/mokksy-client/)            | Java client (`dev.mokksy:mokksy`)                                          |
| [`jvm/mokksy-client-kotlin`](jvm/mokksy-client-kotlin/) | Kotlin Multiplatform client and DSL (`dev.mokksy:mokksy-kotlin`)        |
| [`jvm/mokksy-server`](jvm/mokksy-server/)            | Jar with the native server and a Java launcher                             |
| [`typescript/mokksy`](typescript/mokksy/)            | TypeScript client and server launcher (`@mokksy/mokksy`)                   |
| [`python/`](python/)                                 | Python client and pytest plugin (`mokksy`)                                 |
| [`examples/`](examples/)                             | The code behind the mokksy.dev documentation                               |

## Building from source

```shell
make        # builds and tests the JVM modules
make all    # format, lint, build, Rust checks, integration tests, docs
```

Building needs `cargo`, JDK 17+ and Node 22.18+. `make ci` (what CI runs) also needs `cargo-deny` and
`cargo-llvm-cov`; `make rust-tools` installs both. Run `cargo build` in `rust/` once (and after Rust changes), and
the JVM tests can then run from the IDE.

## License

Mokksy is licensed under the [Apache License 2.0](LICENSE). Mokksy Pro is commercially licensed.

## Contributing

Contributions are welcome. See the [Contributing Guidelines](CONTRIBUTING.md).

[![Buy me a Coffee](https://cdn.buymeacoffee.com/buttons/default-orange.png)](https://buymeacoffee.com/mailsk)
