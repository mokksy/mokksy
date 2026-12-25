# Mokksy for AI APIs

[![Build](https://github.com/mokksy/mokksy/actions/workflows/build.yml/badge.svg?branch=main)](https://github.com/mokksy/mokksy/actions/workflows/build.yml)
![GitHub branch status](https://img.shields.io/github/checks-status/mokksy/mokksy/main)
[![Codacy Badge](https://app.codacy.com/project/badge/Grade/100bb4b0f6744188b86f38464a48da93)](https://app.codacy.com/gh/mokksy/mokksy/dashboard?utm_source=gh&utm_medium=referral&utm_content=&utm_campaign=Badge_grade)
[![Codacy Coverage](https://app.codacy.com/project/badge/Coverage/100bb4b0f6744188b86f38464a48da93)](https://app.codacy.com/gh/mokksy/mokksy/dashboard?utm_source=gh&utm_medium=referral&utm_content=&utm_campaign=Badge_coverage)
[![codecov](https://codecov.io/github/mokksy/mokksy/graph/badge.svg?token=449G80QY5S)](https://codecov.io/github/mokksy/mokksy)

[![Documentation](https://img.shields.io/badge/docs-website-blue)](https://mokksy.dev/)
[![API Reference](https://img.shields.io/badge/api-reference-blue)](https://mokksy.github.io/mokksy/)
[![Ask DeepWiki](https://deepwiki.com/badge.svg)](https://deepwiki.com/mokksy/mokksy)

![Node](https://img.shields.io/badge/Node-22.18+-%23339933.svg?logo=nodedotjs&logoColor=white)
![Python](https://img.shields.io/badge/Python-3.13+-%233776AB.svg?logo=python&logoColor=white)
![Java](https://img.shields.io/badge/JVM-17-%23ED8B00.svg)
![Kotlin API](https://img.shields.io/badge/Kotlin-2.4-%237F52FF.svg?logo=kotlin&logoColor=white)

<img src="docs/mokksy-mascot-256.png" alt="Mokksy mascot" width="256" align="right">

[Mokksy](https://mokksy.dev/) is a mock HTTP server with true response streaming and Server-Sent Events (SSE),
built for testing LLM and agent clients where WireMock-style mocks fall short. One standalone Rust binary serves
the mocks; thin Java, Kotlin, TypeScript and Python clients register stubs, and the real provider SDK under test talks to it.

Full documentation: https://mokksy.dev/. If you are an LLM or agent, read https://mokksy.dev/llms.txt.

[![Buy me a Coffee](https://cdn.buymeacoffee.com/buttons/default-orange.png)](https://buymeacoffee.com/mailsk)

## Supported APIs

1. [OpenAI](https://platform.openai.com/docs/api-reference/)
2. [Anthropic](https://docs.anthropic.com/en/api)
3. [Google Gemini (Gen AI SDK, Vertex AI and Gemini API)](https://cloud.google.com/vertex-ai/generative-ai/docs/model-reference/inference)
4. [Ollama](https://github.com/ollama/ollama/blob/main/docs/api.md)
5. [Agent-to-Agent (A2A) Protocol](https://a2a-protocol.org/latest/specification/)
6. [Model Context Protocol (MCP)](https://modelcontextprotocol.io/specification)

| Feature              | OpenAI         | Anthropic | Gemini | Ollama   | A2A                    | MCP              |
|----------------------|----------------|-----------|--------|----------|------------------------|------------------|
| **Chat / messages**  | ✅              | ✅         | ✅      | ✅        | ✅ (any JSON-RPC method) | ✅ (results, errors) |
| **Streaming**        | ✅              | ✅         | ✅      | ✅ NDJSON | ✅ SSE events           | ✅ SSE `message`  |
| **Tool calls**       | ✅              | ✅         | ✅      | ✅        | -                      | `tools/call`     |
| **Embeddings**       | ✅              | -         | ✅      | ✅        | -                      | -                |
| **Moderation**       | ✅              | -         | -      | -        | -                      | -                |
| **Additional APIs**  | Responses (sync and SSE) | -  | -      | Generate | Agent card             | -                |

Plain HTTP, generic SSE and scripted or live streams work for any API without a dedicated provider.


## Mokksy server

The mock engine is a single standalone Rust binary, `mokksy`. Tests in any language
drive it over HTTP: the real provider SDK talks to the mock endpoint, while a thin client registers stubs through
the admin API (`/__mokksy/*`). Matching, SSE/NDJSON streaming, delays and the request journal all live in the server.

| Component                                       | What it is                                                                     |
|-------------------------------------------------|--------------------------------------------------------------------------------|
| [`rust/`](rust/)                                | Cargo workspace: the server and its provider crates                            |
| [`mokksy-server`](jvm/mokksy-server/)           | Jar with the native server for Linux, macOS and Windows, and a Java launcher   |
| [`mokksy-client`](jvm/mokksy-client/)                | Java client: starts or connects to a server, registers stubs                   |
| [`mokksy-client-kotlin`](jvm/mokksy-client-kotlin/)        | Kotlin Multiplatform client and DSL (JVM, macOS arm64)                         |
| [`typescript/mokksy`](typescript/mokksy/)       | Zero-dependency TypeScript server launcher and client (Node 22.18+)         |
| [`typescript/examples`](typescript/examples/)   | Examples with the official SDKs, run as conformance tests                      |
| [`python`](python/)                             | Python client with a pytest plugin; the wheel bundles the server (Python 3.13+) |

The former `ai-mocks-*` Kotlin mock modules were removed; the Rust server replaces them.

### Rust workspace layout

| Crate               | Responsibility                                                                                  |
|---------------------|-------------------------------------------------------------------------------------------------|
| `mokksy-client`     | Rust client and admin API types, generated from its `openapi.yaml`                              |
| `mokksy-core`       | Transport-neutral engine: stub model, matching, stub store, journal, provider `Registry`        |
| `mokksy-openai`     | OpenAI chat completions (sync and SSE), responses, embeddings, moderation                       |
| `mokksy-gemini`      | Gemini `generateContent` (sync and SSE) and embeddings, Developer API and Vertex AI             |
| `mokksy-anthropic`  | Anthropic messages (sync and SSE)                                                               |
| `mokksy-ollama`     | Ollama chat, generate (sync and NDJSON) and embed                                               |
| `mokksy-a2a`        | A2A: JSON-RPC results, errors and SSE event streams for any method name (1.0.0 `SendMessage`; 0.3.0 `message/send` also works) |
| `mokksy-mcp`        | MCP: stateless JSON-RPC results/errors that echo the request `id` (JSON or SSE `message`)       |
| `mokksy`            | axum adapter: admin API, mock handler, wire framing, `mokksy` binary                     |

Providers only turn a stub's `respond` spec into a body or a list of frames; the server owns delays and streaming.
To add a provider, create a crate that exposes `register(&mut Registry)` and add one line to `default_registry()`
in `mokksy`. Embedders can also call `app_with(registry)` with their own encoders.

### Usage

Java (no Kotlin runtime needed):

```java
try (var mokksy = MokksyServer.start()) {
    mokksy.openai().chat().model("gpt-6-luna").userMessageContains("hello").replyText("Hi there");
    // point the official OpenAI SDK at mokksy.baseUrl() + "/v1"
}
```

Kotlin Multiplatform (`dev.mokksy:mokksy-kotlin`, package `dev.mokksy.kotlin.client`). It does not use the
Java client, and every call that talks to the server is `suspend`:

```kotlin
// In common code, connect to a server you started separately (see "Remote server").
// On the JVM, MokksyServer.start() launches one for you.
val mokksy = MokksyServer.connect("http://127.0.0.1:4242")

mokksy.openai().chat().model("gpt-6-luna").userMessageContains("stream me") respondsStream {
    chunks = listOf("All", " we", " need")
    delayBetweenChunks = 10.milliseconds
}
```

Targets are `jvm` and `macosArm64`.

TypeScript:

```ts
const server = await MokksyServer.start(); // runs the mokksy process
const mokksy = new MokksyClient(server.baseUrl);
await mokksy.openaiChat().model("gpt-6-luna").userMessageContains("hello").replyText("Hi there");
server.close();
```

The chat builders of OpenAI, Anthropic, Gemini and Ollama implement `ChatApi`, so the same method names work for each
provider, and in each client. For example, `toolCall(name, arguments)` then `replyToolCalls()` asks for a tool call
(Python: `tool_call`, `reply_tool_calls`).

Add one dependency; it brings `mokksy-server`, so there is nothing to install:

```kotlin
testImplementation("dev.mokksy:mokksy:$mokksyVersion")
```

The JVM clients run the first server binary they find:

1. `-Dmokksy.bin` or `MOKKSY_BIN`
2. `rust/target/{debug,release}/mokksy` in the working directory or its parents
3. the one inside `mokksy-server.jar`, unpacked to the temp directory
4. `mokksy` on `PATH`

In this repository, run `cargo build` in `rust/` once and JUnit tests start straight from the IDE (rebuild after
changing Rust code).

For Gemini, use `gemini()` in Java and Kotlin, and in raw stubs `gemini.generate`, `gemini.generate.stream` or
`gemini.embed` (with `embeddings`, an array of vectors).
`gemini().model(model)` stubs the SDK's default API version, `v1`; use `model(model, "v1beta")` for older SDKs or LangChain4j.
`gemini().vertex(project, location)` serves the same builders on the Vertex AI routes (`v1beta1` by default).

```java
var gemini = mokksy.gemini();
// function results are matched anywhere in the history, so later turns match too; add once() if that matters
gemini.model(model).toolResult("get_weather").replyText("It is sunny.");
// structured output is the JSON text of the reply
gemini.model(model).matchEquals("/generationConfig/responseMimeType", "\"application/json\"").replyText("{\"city\":\"Tallinn\"}");
gemini.model(model).replyBlocked("SAFETY");          // no candidates; promptFeedback has the block reason
gemini.model(model).replyTokenCount(1234);           // countTokens
gemini.embed("gemini-embedding-001").taskType("RETRIEVAL_QUERY").replyEmbeddings(new float[] {0.1f, 0.2f});
```

Replies also take `usage(...)` overrides, `safetyRating(...)` and raw `Part` objects (`part(...)`, then `replyParts()`).
Give one vector per input. Multimodal embedding models merge a list of strings into one input.
One `embed(model)` stub answers `embedContent`, `batchEmbedContents` and Vertex AI `predict` (`text-embedding-*`).

Python ([guide](python/README.md)):

```python
with MokksyServer.start() as mokksy:  # runs the mokksy process
    mokksy.openai.chat().model("gpt-6-luna").user_message_contains("hello").reply_text("Hi there")
```

In pytest, the `mokksy` fixture gives each test its own scope of a shared server.

### Install the server

JVM users can skip this: the jar already contains the server. Otherwise, with Homebrew (macOS and Linux):

```shell
brew tap mokksy/mokksy https://github.com/mokksy/mokksy
brew install mokksy
```

Or download an archive from [Releases](https://github.com/mokksy/mokksy/releases):
`mokksy-<version>-<platform>.tar.gz` (`.zip` on Windows), where `<platform>` is `linux-x86_64`, `linux-aarch64`,
`macos-aarch64` or `windows-x86_64`. Each has a `.sha256` file:

```shell
shasum -a 256 -c mokksy-<version>-<platform>.tar.gz.sha256
tar -xzf mokksy-<version>-<platform>.tar.gz
./mokksy --version
```

### Remote server

Run the server anywhere, from the binary or the jar:

```shell
mokksy --host 0.0.0.0 --port 4242
java -jar mokksy-server.jar --host 0.0.0.0 --port 4242
```

Or run the [`mokksy/mokksy`](https://hub.docker.com/r/mokksy/mokksy) Docker image (Linux amd64 and arm64). Arguments
after the image name go to the server, except `--host`: the image always listens on `0.0.0.0`. `--init` makes Ctrl-C
work:

```shell
docker run --rm --init -p 127.0.0.1:4242:4242 mokksy/mokksy:<version>
docker run --rm --init -p 127.0.0.1:4242:4242 -v "$PWD/stubs.yaml:/stubs.yaml:ro" mokksy/mokksy:<version> --config /stubs.yaml
```

Then connect to it instead of starting one:

```java
var mokksy = MokksyServer.connect("http://mokksy.internal:4242"); // Java; in Kotlin, a suspend call
```

```ts
const mokksy = await MokksyClient.connect("http://mokksy.internal:4242");
```

For test suites that can run either way, use `MokksyServer.open()` in Java or Kotlin/JVM, or
`await MokksyClient.open()` in TypeScript. Set `MOKKSY_URL` to connect to a caller-managed server. When it is
unset, the client starts a local process using `MOKKSY_BIN` or the launcher's default binary lookup. The
`open()` arguments `url` and `binary` override their respective environment variables. A selected URL takes
precedence over launching the binary.

`close()` leaves a remote server running. Its stubs and journal are shared, so `reset()` and
`verifyNoUnexpectedRequests()` affect everyone using it. The admin API has **no authentication**: expose it only on a
trusted network. Use the same version of server and client.

Request bodies, including stub registrations, are limited to 2 MiB. Set `MOKKSY_MAX_BODY_BYTES` to raise the limit,
for example for tests that send images or files: `MOKKSY_MAX_BODY_BYTES=20971520`. Set it where the server runs; a server started by
a client inherits the client's environment. A request over the limit gets `413` and shows up in the unmatched requests.

### Request log

The server prints every request it receives to stderr: method, path, the stub that matched (or why none did) and
the body, cut at 2000 characters. Headers and query strings are left out. A server started by the Java or Kotlin
client forwards the log to `System.err`, so it shows up in test output. For Java tests run with Gradle, set
`testLogging.showStandardStreams = true`. The log is colored in a terminal; set `NO_COLOR=1` to turn colors off or
`FORCE_COLOR=1` to turn them on.

### Mocking plain HTTP in Java and Kotlin

Use `stub(method, path)` for a fixed HTTP endpoint. The returned handle exposes its requests and match count.

```java
try (var scope = mokksy.scope()) {
    var health = scope.stub(HttpStub.Method.GET, "/health").reply("ok");
    // Run the application against scope.baseUrl().
    assertThat(health.matchCount()).isEqualTo(1);
    scope.stub(HttpStub.Method.POST, "/items")
        .replyHeader("Location", "/items/42")
        .replyJson(201, "{\"id\":42}");
}
```

```kotlin
mokksy.withScope { scope ->
    scope.stub(HttpStub.Method.DELETE, "/cache").reply(status = 204)
    scope.stub(HttpStub.Method.POST, "/items").reply(
        body = """{"id":42}""",
        status = HttpStub.BodyStatus(201),
        contentType = "application/json",
        headers = mapOf("Location" to "/items/42"),
    )
}
```

For negative tests, response bodies are sent as supplied. A test can serve truncated JSON with an
`application/json` content type. Provider builders do the same with `replyError(200, body, "application/json")`, for example a
chat completion whose tool call arguments are not valid JSON; the `stream` kind breaks a stream mid-frame or drops the
connection. Provider replies such as `replyText` keep the provider's wire format, and send values such as a finish
reason or model as given. Use `register(json)` for the full server schema, including regex paths,
query parameters, cookies and priority.

### Isolating tests

Tests that share a server can each take a scope: private stubs and a private request log, with no unique model names
to invent.

```java
try (var scope = mokksy.scope()) {
    scope.openai().chat().replyText("Hello");
    // point the OpenAI SDK at scope.baseUrl() + "/v1"
    scope.verifyNoUnexpectedRequests();   // only this scope's requests
}                                         // removes only this scope's stubs and requests
```

In Kotlin, `mokksy.withScope { scope -> ... }`; in TypeScript, `const scope = mokksy.scope()` and `await scope.reset()`
when done. A scope's `baseUrl` is the server's plus `/__scope/<id>`, so the SDK under test needs nothing but that URL.
Stubs registered on the server itself, including those of a config file, still answer in every scope, after the
scope's own. Calls on the server itself (`reset()`, `verify...`) cover all scopes.

### Checking what a stub received

Every `reply*` method returns the registered stub:

```java
var weather = mokksy.openai().chat().userMessageContains("weather").replyText("Sunny");
// ... run the code under test
weather.verify(1);                                     // served exactly one request
assertThat(weather.requests().get(0).body("/messages/0/content")).contains("Tallinn");
weather.remove();
```

`requests()` and `unmatchedRequests()` return `RecordedRequest`s with `method()`, `path()`, `headers()`, `query()`,
`scope()`, `matchedStub()`, `closestStub()` and `receivedAtMs()`. In Java, `body()` and `body("/json/pointer")` return
a JSON string's content or the JSON text of any other value, and `body(Map.class)` or `body("/messages", Message[].class)`
convert it; each gives `null` when there is no value. In Kotlin the fields are properties, `body()` returns a `JsonElement`
and `body("/json/pointer")` a `JsonElement?`: `null` when the path is missing and `JsonNull` for JSON null; decode
either with `Json.decodeFromJsonElement<T>()`. `register(json)` and `agentCard(...)` return a `RegisteredStub` too. A
failed `verify` throws an `AssertionError` that lists the unmatched requests that came closest to the stub.

Explicit stub IDs must be nonempty and unique among active stubs and retained request matches. Clear the matching request history before reusing a served stub’s ID. A scoped client can remove only its own stubs.

In TypeScript `reply*` returns a `RegisteredStub` with `id`, `matchCount()`, `requests()`, `remove()` and `verify({ times })`. A failed `verify` throws an `AssertionError` that lists the unmatched requests that came closest to the stub.

### Admin API

The contract is the OpenAPI 3 document [`openapi.yaml`](rust/crates/mokksy-client/openapi.yaml), published at
<https://mokksy.github.io/mokksy/api/mokksy.oas3.yaml>.

| Endpoint                         | Purpose                                                                |
|----------------------------------|------------------------------------------------------------------------|
| `POST /__mokksy/stubs`           | Register a stub (`{method, path, match, once, respond}`); returns `id`  |
| `GET /__mokksy/stubs`            | Registered stubs with their `matchCount`                                |
| `DELETE /__mokksy/stubs/{id}`    | Remove one stub; ends its open live streams                             |
| `DELETE /__mokksy/stubs`         | Remove all stubs; ends open live streams                                |
| `GET /__mokksy/requests`         | Journal of all received requests; `?stub={id}` for those one stub served |
| `DELETE /__mokksy/requests`      | Clear the journal and match counts, keep the stubs                      |
| `GET /__mokksy/unmatched`        | Requests that matched no stub (answered with `404`)                     |
| `POST /__mokksy/reset`           | Clear stubs and journal; ends open live streams                         |
| `GET /__mokksy/kinds`            | Registered `respond` kinds and the fields each one reads                |
| `GET /__mokksy/health`           | Liveness                                                                |

A journal entry keeps the request body exactly. A UTF-8 body comes as `bodyText`, any other as `bodyBase64`, and
`body` holds its parsed form: JSON as is, a form or multipart body as an object by field name, other text as a
string, `null` for bytes that did not parse. A body over the size limit is not kept and the entry says
`"bodyDropped": "tooLarge"`. `bodyContains` and the `text` matcher read the exact bytes, so `(?-u)` patterns such
as `\x89PNG.*` match binary bodies.

Registration fails with `400` on unknown fields (including fields of `respond` that its `kind` does not use), on a
`respond` field of the wrong type, on a matcher without `equals`, `equalsOrMissing`, `contains`, `matches` or `near`, and
on a matcher path that is not a body pointer or a known target.

How the admin API grows, as the design direction during the alphas and not a compatibility promise: new endpoints,
new optional fields and new `respond` kinds are added, and clients ignore response fields they do not know.
`/stubs`, `/requests`, `/unmatched` and `/streams` describe HTTP, so `path` stays required and `method` keeps its HTTP
meaning; other transports get resources of their own. The Rust crates make no compatibility promise.

`?scope={id}` limits admin listing, removal, clearing and reset to one scope. Use `?unscoped=true` to limit
those operations to stubs, requests and streams without a scope. Omitting both filters covers every scope.
A stub registered with `?scope={id}` matches only requests under `/__scope/{id}`.

To check that every stub was used, call `verifyNoUnmatchedStubs()` on the Java, Kotlin or TypeScript client. It
fails if a registered stub has not matched any request since the journal was last cleared.

Stub matchers are JSON paths with `*` and `[key=value]` filters (for example `/messages/[role=user]/content`), `**` for any
depth and `{a,b}` for either key;
a matcher `path` can also be `header:<name>`, `query:<name>`, `cookie:<name>`, `path` or `method`, and `matches` is a regular
expression over the whole value (for example `{"path": "header:x-tenant", "matches": "ac.*"}`);
the server prefers a matching stub in the request's scope, then more matching conditions, higher `priority`,
an exact path over a regex path, and finally earlier registration. The request log warns when registration order
breaks the tie, except for `once` stubs, which queue in that order. `respond.kind` selects the encoder (`raw`, `sse`, `openai.chat`,
`openai.chat.stream`, `anthropic.messages`, `ollama.chat`, ...); `delayMs` and `chunkDelayMs` apply to all of them,
and `respond.headers` adds response headers.

The clients' `header(name, value)` requires a request header, for example an API key per caller.

Besides `method`, `path`, `headers` and `match`, a stub can require `query`, `cookies`, `cookiePatterns`,
`absentCookies` and `bodyContains` (substrings of the raw body), and can set `pathIsRegex`. A URL-encoded or multipart
body is matched by field name: `/user`, `/avatar/filename`. A `404` names the closest stub and the conditions it failed.

The server also speaks cleartext HTTP/2 (prior knowledge) on the same port. `--quiet` silences the request log.

### Tool calls

A chat stub can answer with tool calls instead of, or along with, text. The second stub below also matches the tool
result, so it is more specific and answers the next turn of the agent loop:

```java
mokksy.openai().chat().userMessageContains("weather")
    .toolCall("get_weather", "{\"city\":\"Tallinn\"}")
    .replyToolCalls();                                  // streaming: replyStream(List.of())
mokksy.openai().chat().userMessageContains("weather")
    .toolResultContains("sunny")
    .replyText("It is sunny");
```

`openai().responses()` replies with `function_call` output items the same way:

```java
mokksy.openai().responses().userMessageContains("weather")
    .toolCall("get_weather", "{\"city\":\"Tallinn\"}")
    .replyToolCalls();                                  // streaming: replyStream(List.of())
```

`anthropic().messages()`, `gemini().model(...)` and `ollama().chat()` have the same methods, and so do the Kotlin,
TypeScript and Python clients. In raw JSON the field is `"toolCalls": [{"name": "get_weather", "arguments": {...}}]`, with an
optional `id`, on `openai.chat`, `anthropic.messages`, `gemini.generate`, `ollama.chat` and their `.stream` kinds
(Gemini and Ollama send an `id` only when set). Every LLM kind uses the same reply field names: `text`,
`chunks`, `toolCalls`, `finishReason`, `messageId`, `model`; `openai.responses` and its `.stream` kind also take
`toolCalls`. A kind rejects a field it cannot honour. The finish reason
defaults to `tool_calls` or `tool_use` (OpenAI, Anthropic); Gemini defaults to `STOP` and Ollama to `stop`.

### Config file

`mokksy --config stubs.yaml` (or `MOKKSY_CONFIG=stubs.yaml`) registers stubs before the port opens. The format
is a list of `stubs`, each in the admin API `Stub` format, with provider kinds, `match`, `priority` and `once`:

```yaml
stubs:
  - name: hello
    method: POST
    path: /v1/chat/completions
    match:
      - path: /model
        equals: gpt-6-luna
    respond:
      kind: openai.chat
      text: Hello
```

An entry without `respond` (including the removed legacy `response` format) stops the start. `sse`, `stream` and
`live` accept `status` (default `200`).

### Scripted and live streams

`respond.kind: "stream"` plays a script. Each step is `{"action", "data"?, "dataBase64"?, "event"?, "delayMs"?}` and
waits its own `delayMs`. `chunk` sends a frame; `error` sends one too, as an SSE `event: error` frame by default, and the
stream continues; `abort` drops the connection mid-body. A string `data` is sent as is, any other JSON value (`null`
too) as compact JSON, and `dataBase64` as its decoded bytes; a step without either sends an empty frame. `framing` is
`sse` (default), `ndjson` or `raw`. Payloads are never decoded or replaced, so invalid UTF-8, malformed JSON and NUL
bytes reach the client as given; `sse` only splits the bytes into `data:` lines at CR, LF and CRLF. `contentType`
replaces the framing's content type, e.g. `raw` steps sent as `text/event-stream` to simulate a broken SSE stream.

```json
{"path": "/events", "respond": {"kind": "stream", "steps": [
  {"action": "chunk", "data": "hello"}, {"action": "chunk", "data": {"n": 2}, "delayMs": 200},
  {"action": "chunk", "dataBase64": "/w=="}, {"action": "error", "data": "upstream failed"},
  {"action": "abort", "delayMs": 50}]}}
```

A `raw` reply sends bytes with `bodyBase64` instead of `body`; its content type then defaults to
`application/octet-stream`.

`respond.kind: "live"` holds the connection open so a test can feed it. The id of each open stream is returned in the
`x-mokksy-stream-id` response header and listed by `GET /__mokksy/streams`. Send commands,
which have the step shape without `delayMs` and with `close` (`{"action": "close"}` ends the body cleanly), with `POST /__mokksy/streams/{id}/commands`, or as JSON text messages on the
WebSocket `GET /__mokksy/streams/{id}/ws`. In Java:

```java
server.stream("/events").replyLive();
// client opens POST /events ...
var live = server.awaitLiveStream("/events", Duration.ofSeconds(5));
live.chunk("hello").error("slow down");
live.close();
```

In TypeScript the commands are the same; delays and the timeout are in milliseconds:

```ts
import { StreamScript } from "@mokksy/mokksy";

await mokksy.stream("/events").replyScript(new StreamScript().chunk("hello").chunk({ n: 2 }, { delay: 200 }));

await mokksy.stream("/live").replyLive();
// ... the code under test POSTs to /live
const live = await mokksy.awaitLiveStream("/live", 5_000);
await live.chunk("hello");
await live.close();
```

`stream(path)` stubs `POST`; for a live `GET` stream, such as an MCP client's, register
`{ method: "GET", path, respond: { kind: "live" } }` with `register(...)`.

### A2A

`mokksy.a2a()` mocks Agent2Agent JSON-RPC (`POST /`); `mokksy.agentCard(json)` serves the agent card. The server only
sees a method name and a payload, so any A2A version can be mocked; the repo's models and client are **1.0.0**:

```java
mokksy.a2a().method("SendMessage").replyResult("{\"task\":{\"id\":\"t1\"}}");
mokksy.a2a().method("SendStreamingMessage").delayBetweenChunks(Duration.ofMillis(50)).replyEvents(events);
```

Kotlin has a typed DSL over the 1.0.0 models (`A2aMock`: `sendMessage() responds { task { ... } }`); `a2a-client` is
the matching 1.0.0 client (`SendMessage`, `GetTask`, `SendStreamingMessage`, `SubscribeToTask`, ...). Stub paths can be
prefixed (`a2a(path)`) so tests share one server.
Verified with the official `@a2a-js/sdk` over JSON-RPC and HTTP+JSON streaming in
[`typescript/examples/a2a.test.ts`](typescript/examples/a2a.test.ts). For the HTTP+JSON binding, stub
`a2a(prefix + "/message:stream").bareEvents().replyEvents(...)`; unary HTTP+JSON replies are not enveloped, so use a
`raw` stub.
Not ported: push-notification receiving, because the Rust server does not initiate webhook callbacks.

### MCP

`mokksy.mcp()` mocks a Model Context Protocol server endpoint (default `/mcp`). Stubs match a JSON-RPC `method` and
its params and supply the `result`; there is no session state, so any request can be served by any stub:

```java
mokksy.mcp().method("tools/call").toolName("weather").replyToolText("Sunny");
mokksy.mcp().method("tools/list").replyResult("{\"tools\":[]}");
mokksy.mcp().method("resources/read").resourceUri("file:///x").replyRpcError(-32002, "Resource not found");
```

The provider is method-agnostic and not tied to one protocol revision. A tool call with the official TypeScript SDK is
covered by [`typescript/examples/mcp.test.ts`](typescript/examples/mcp.test.ts); other SDKs are not verified. It does not implement server-initiated streams such as `subscriptions/listen`.

## Conformance suite

`jvm/conformance/` runs the original OpenAI, Anthropic and Ollama integration tests against `mokksy`
through a thin shim; they are the guardrails for the Rust server.

## How to build

Building project locally:

```shell
cd jvm && ./gradlew build
```

or using Make:

```shell
make        # builds and tests the JVM modules
make all    # format, lint, build, Rust checks, integration tests, docs
```

Rust and client targets:

| Target                  | Does                                                                                  |
|-------------------------|---------------------------------------------------------------------------------------|
| `make rust-build`       | `cargo build` for the workspace                                                       |
| `make rust-verify`      | `cargo fmt --check`, `clippy -D warnings`, and Rust unit tests                        |
| `make rust-coverage`    | Rust tests with line coverage, written to `rust/target/lcov.info`. Needs `rustup component add llvm-tools-preview` and `cargo install cargo-llvm-cov --locked` |
| `make rust-deny`        | Checks dependencies for advisories, licenses and sources (`rust/deny.toml`). Needs `cargo install cargo-deny --locked` |
| `make integration-test` | Builds the binary, then runs the Java/Kotlin (JUnit) and TypeScript client tests      |

The client tests start the real `mokksy` binary and drive it with the official OpenAI and Anthropic SDKs.
Requires a Rust toolchain (`cargo`), JDK 17+ and Node 22.18+.
`make ci` (what CI runs) also needs `cargo-deny` and `cargo-llvm-cov`; `make rust-tools` installs them (`rustup component add llvm-tools-preview`, then
`cargo install cargo-deny cargo-llvm-cov --locked`). `make ci` stops early if either is missing.

## License

[Elastic License 2.0](LICENSE). You can use, modify and redistribute Mokksy, including on your own machines, in CI and
inside your company. You may not offer it to third parties as a hosted or managed service. This summary is not the
license; the [LICENSE](LICENSE) text applies. Versions released earlier under Apache-2.0 remain under Apache-2.0.
Release archives list the licenses of the bundled third-party crates in `NOTICES`.

## Contributing

I do welcome contributions! Please see the [Contributing Guidelines](CONTRIBUTING.md) for details.
