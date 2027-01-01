<div align="center">

<img src="docs/mokksy-mascot-256.png" alt="Mokksy mascot" width="180">

# Mokksy

**A mock server for testing code that calls LLMs, agents and HTTP APIs.**

[Website](https://mokksy.dev/) · [Quick start](#get-started) · [Examples](#examples) · [Guides](https://mokksy.dev/docs/mokksy/) · [Blog](https://mokksy.dev/blog/)

[![Documentation](https://img.shields.io/badge/docs-mokksy.dev-blue)](https://mokksy.dev/)
[![Build](https://github.com/mokksy/mokksy/actions/workflows/build.yml/badge.svg?branch=main)](https://github.com/mokksy/mokksy/actions/workflows/build.yml)
[![codecov](https://codecov.io/github/mokksy/mokksy/graph/badge.svg?token=449G80QY5S)](https://codecov.io/github/mokksy/mokksy)
[![Ask DeepWiki](https://deepwiki.com/badge.svg)](https://deepwiki.com/mokksy/mokksy)
![Node](https://img.shields.io/badge/Node-22.18+-%23339933.svg?logo=nodedotjs&logoColor=white)
![Python](https://img.shields.io/badge/Python-3.13+-%233776AB.svg?logo=python&logoColor=white)
![Java](https://img.shields.io/badge/JVM-17+-%23ED8B00.svg)
![Kotlin](https://img.shields.io/badge/Kotlin-2.4-%237F52FF.svg?logo=kotlin&logoColor=white)
</div>

> [!NOTE]
> Mokksy 1.0 is in preview, and APIs may still change. Coming from `1.0.0-alpha.2` or earlier? Read the
> [breaking changes](CHANGELOG.md#100-alpha3).

Mokksy stands in for **OpenAI, Anthropic, Google Gemini, Ollama, MCP, A2A** and any other HTTP API while your tests run.
Your code keeps its real SDK and only changes the base URL. It is one native server written in Rust, with clients for
TypeScript, Python, Java and Kotlin.

- **No API keys, no token bills.** Tests run locally and in CI, with the same answer every time.
- **Real wire format.** [SSE and NDJSON streams](https://mokksy.dev/docs/mokksy/server/#scripted-streams) are sent chunk by chunk, so you test what your client actually parses.
- **Failures on demand.** [Provider errors, slow replies, broken streams and dropped connections](https://mokksy.dev/blog/test-http-failures/).
- **Streams you can drive.** Hold an [SSE or HTTP stream](https://mokksy.dev/docs/mokksy/server/#live-streams) or a WebSocket open and send each message from the test.
- **See what your code sent.** [Verify requests](https://mokksy.dev/docs/mokksy/clients/#verification), and wait for requests, replies and webhooks in one [ordered journal](https://mokksy.dev/docs/mokksy/server/#query-events).
- **Same names in every language.** `sse`, `replyStream` and `verify` mean the same in all four clients (Python uses `reply_stream`).
- **No client needed.** Any language can use the [HTTP admin API](https://mokksy.dev/docs/mokksy/server/#admin-api) or [YAML stub files](https://mokksy.dev/docs/mokksy/file-config/).

## Get started

Add the client as a test dependency. It includes the server, so there is nothing else to install.

| Language   | Install                                                          | Needs        |
|------------|------------------------------------------------------------------|--------------|
| TypeScript | `npm install --save-dev @mokksy/mokksy`                          | Node 22.18+  |
| Python     | `pip install mokksy` (with a pytest plugin)                      | Python 3.13+ |
| Java       | Maven `dev.mokksy:mokksy` (scope `test`)                         | Java 17+     |
| Kotlin     | `testImplementation("dev.mokksy:mokksy-kotlin:$mokksyVersion")`  | Java 17+, Kotlin 2.3+     |

Use the [current version on Maven Central](https://central.sonatype.com/artifact/dev.mokksy/mokksy) for the JVM.
The bundled server runs on Linux (x86_64, aarch64), macOS (aarch64) and Windows (x86_64).

Then stub a reply and point your SDK at the server:

```ts
import { Mokksy } from "@mokksy/mokksy";

const mokksy = await Mokksy.start();
await mokksy.openai.chat().userMessageContains("hello").replyText("Hi there");
// new OpenAI({ apiKey: "test", baseURL: `${mokksy.baseUrl}/v1` }) now answers "Hi there"
await mokksy.close();
```

<details>
<summary>Python</summary>

```python
from mokksy import Mokksy

with Mokksy.start() as mokksy:
    mokksy.openai.chat().user_message_contains("hello").reply_text("Hi there")
    # OpenAI(api_key="test", base_url=f"{mokksy.base_url}/v1")
```

In pytest, the `mokksy` fixture gives each test its own scope of a shared server.

</details>

<details>
<summary>Java</summary>

```java
try (var mokksy = Mokksy.start()) {
    mokksy.openai().chat().userMessageContains("hello").replyText("Hi there");
    // point the OpenAI SDK at mokksy.baseUrl() + "/v1"
}
```

</details>

<details>
<summary>Kotlin</summary>

```kotlin
Mokksy.start().use { mokksy -> // JVM; in common code, Mokksy.connect(url)
    mokksy.openai.chat { userMessageContains("hello") } replyText "Hi there"
    // point the OpenAI SDK at mokksy.baseUrl() + "/v1"
}
```

</details>

Or paste this prompt into your coding agent:

```text
Read https://mokksy.dev/llms.txt, then add Mokksy to this project and write a test that mocks the LLM or HTTP API it calls.
```

Next: [Quick start](https://mokksy.dev/docs/mokksy/quick-start/) ·
[First integration test](https://mokksy.dev/docs/mokksy/first-integration-test/) ·
[Client libraries](https://mokksy.dev/docs/mokksy/clients/)

## Examples

The examples use TypeScript and assume `const mokksy = await Mokksy.start()` from above.

### Test what your UI does with a streaming answer

```ts
await mokksy.openai.chat().model("train").replyStream(["The train leaves", " at 18:10."], { chunkDelayMs: 50 });
```

The official SDK receives two deltas. [How to test streaming LLM responses](https://mokksy.dev/blog/test-streaming-llm-responses/)

### Drop the connection halfway through

`sse(path)` scripts the events yourself, including the ways they go wrong.

```ts
import { SseScript } from "@mokksy/mokksy";

await mokksy.sse("/events").replyScript(
  new SseScript()
    .comment("keep-alive")
    .send({ text: "Hel" }, { event: "delta", id: "1" })
    .sendRaw('data: {"cut off') // broken on purpose
    .abort({ delayMs: 50 }),
);
```

### Hit a rate limit

The server builds the error body the provider's SDK expects, so your code gets its real `RateLimitError`.

```ts
await mokksy.openai.chat().model("busy").replyError(429, { message: "Slow down", retryAfterMs: 2_000 });
```

### Make the model call a tool

Script the tool call, then answer the follow-up that carries the result.

```ts
await mokksy.openai.chat().model("agent").once()
  .reply({ toolCall: { name: "get_weather", arguments: { city: "Tallinn" } } });
await mokksy.openai.chat().model("agent").toolResultContains("sunny").replyText("It is sunny in Tallinn.");
```

[How to verify a tool call used the right order](https://mokksy.dev/blog/test-llm-tool-workflows/)

### Mock a REST API and check the request

```ts
const rates = await mokksy.post("/v1/rates").body("/weight_grams", 750)
  .replyJson({ amount_minor: 695, currency: "EUR" });
// ...run your checkout...
await rates.verify(1);
await mokksy.verifyNoUnexpectedRequests();
```

[Testing a third-party API](https://mokksy.dev/blog/mock-third-party-http/) ·
[Request matching](https://mokksy.dev/docs/mokksy/server/#request-part-matchers)

### Send each event from the test

A live stub holds the connection open, so the test decides when the next event arrives.

```ts
const feed = await mokksy.sse("/feed").replyLive();
// ...your client connects to `${mokksy.baseUrl}/feed`...
const stream = await feed.awaitConnection(5_000);
await stream.send({ status: "queued" });
await stream.send({ status: "done" });
await stream.close();
```

### Call your application back with a webhook

As a payment provider would, and wait until your application accepts it.

```ts
import { EventQuery } from "@mokksy/mokksy";

await mokksy.register({
  method: "POST",
  path: "/payments",
  reply: { kind: "raw", status: 202 },
  then: [{ action: "webhook", url: "http://127.0.0.1:9000/hook", data: { status: "paid" }, delayMs: 200 }],
});
// ...your application pays...
await mokksy.awaitOrder([EventQuery.request("/payments"), EventQuery.webhookReply().status(200)]);
```

Only `http` URLs on loopback hosts are accepted unless you list others in `MOKKSY_WEBHOOK_HOSTS`.
[Webhooks](https://mokksy.dev/docs/mokksy/server/#webhooks)

### Mock a WebSocket API

Greet on connect, answer matching messages, and read what your client sent.

```ts
import { StreamScript } from "@mokksy/mokksy";

const realtime = await mokksy.webSocket("/realtime")
  .onOpen().reply(new StreamScript().send({ type: "session.created" }));
await mokksy.webSocket("/realtime").onMessage()
  .body("/type", "response.create")
  .reply(new StreamScript().send({ type: "response.done" }));
// ...your client connects and sends a message...
const socket = await realtime.awaitConnection(5_000);
const message = await socket.awaitMessage(5_000);
await socket.close(1000, "done");
```

## Supported APIs

| Feature             | [OpenAI](https://mokksy.dev/docs/ai/openai/) | [Anthropic](https://mokksy.dev/docs/ai/anthropic/) | [Gemini](https://mokksy.dev/docs/ai/gemini/) | [Ollama](https://mokksy.dev/docs/ai/ollama/) | [A2A](https://mokksy.dev/docs/ai/a2a/) | [MCP](https://mokksy.dev/docs/ai/mcp/) |
|---------------------|--------------------------|-----------|--------------------------|----------|---------------------------|----------------------|
| **Chat / messages** | ✅                        | ✅         | ✅                        | ✅        | ✅ any JSON-RPC method     | ✅ results and errors |
| **Streaming**       | ✅ SSE                    | ✅ SSE     | ✅ SSE                    | ✅ NDJSON | ✅ SSE events              | ✅ SSE `message`      |
| **Tool calls**      | ✅                        | ✅         | ✅                        | ✅        | -                         | `tools/call`         |
| **Embeddings**      | ✅                        | -         | ✅                        | ✅        | -                         | -                    |
| **Other**           | Responses API, moderation | -         | Vertex AI, `countTokens` | Generate | Agent card                | -                    |

To mock a provider's error, call `replyError` on its builder, or register the reply kind `openai.error`,
`anthropic.error`, `gemini.error` or `ollama.error` with `status`, `message` and, except for Ollama, an optional `type`.

Framework and SDK guides: [OpenAI SDK](https://mokksy.dev/docs/integrations/openai-sdk/),
[Anthropic SDK](https://mokksy.dev/docs/integrations/anthropic-sdk/),
[LangChain4j](https://mokksy.dev/docs/integrations/langchain4j/),
[Spring AI](https://mokksy.dev/docs/integrations/spring-ai/),
[Spring Boot](https://mokksy.dev/docs/integrations/spring-boot/),
[Quarkus](https://mokksy.dev/docs/integrations/quarkus/).
Coming from WireMock? Read the [comparison](https://mokksy.dev/docs/compare/wiremock/).

## Run it anywhere

Run the server on its own for other languages, or to share one between services:

```shell
docker run --rm --init -p 127.0.0.1:4242:4242 mokksy/mokksy
# or
brew tap mokksy/mokksy https://github.com/mokksy/mokksy && brew install mokksy
```

In GitHub Actions, [Setup Mokksy](https://github.com/marketplace/actions/setup-mokksy) installs it and starts it for the job:

```yaml
- uses: mokksy/setup-mokksy@v1
  with:
    start-server: true
```

[Server](https://mokksy.dev/docs/mokksy/server/) · [Docker](https://mokksy.dev/docs/mokksy/docker/) ·
[GitHub Actions](https://mokksy.dev/docs/mokksy/github-actions/) ·
[Release binaries](https://github.com/mokksy/mokksy/releases) ·
[Admin API reference](https://mokksy.dev/api/)

## How it works

```mermaid
flowchart LR
    test["Your test<br/>client library or plain HTTP"]

    subgraph server["mokksy server (Rust)"]
        admin["Admin API<br/>/__mokksy/*"]
        stubs[("Stubs")]
        journal[("Journal")]
        mock["Mock endpoints"]
        admin -->|register| stubs
        admin -->|query| journal
        stubs -->|match| mock
        journal ---|record| mock
    end

    app["Your application<br/>with its real SDK"]

    test <-->|"stub, verify"| admin
    mock <-->|"HTTP, SSE, NDJSON,<br/>WebSocket, webhooks"| app
```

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
