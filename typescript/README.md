# Mokksy for TypeScript

- [`mokksy/`](mokksy/): `MokksyServer` runs the `mokksy` process, `MokksyClient` registers stubs on it (chat, responses,
  embeddings and moderation for OpenAI, plus Anthropic, Gemini, MCP and A2A).
- [`examples/`](examples/): the official OpenAI, Anthropic, Gemini, Ollama, MCP and A2A (`@a2a-js/sdk`) SDKs against the mock; they are the
  conformance tests.

```ts
import { MokksyClient, MokksyServer } from "@mokksy/mokksy";

const server = await MokksyServer.start(); // MOKKSY_BIN, or mokksy on PATH
const mokksy = new MokksyClient(server.baseUrl);

await mokksy.openaiChat().userMessageContains("hello").replyText("Hi there");
// point the OpenAI SDK at `${mokksy.baseUrl}/v1`
await server.close();
```

To make the model ask for a tool:

```ts
await mokksy.openaiChat().userMessageContains("weather").toolCall("get_weather", { city: "Tallinn" }).replyToolCalls();
```

Responses, embeddings and moderation:

```ts
await mokksy.openaiResponses().model("gpt-6-luna").instructionsContains("pirate").replyText("Arr!");
await mokksy.openaiResponses().model("gpt-6-luna").replyStream(["Ar", "r!"]);
await mokksy.openaiResponses().userMessageContains("weather").toolCall("get_weather", { city: "Tallinn" }).replyToolCalls();
await mokksy.openaiEmbeddings().model("my-embed").replyEmbeddings([0.25, 0.5]);
await mokksy.openaiModeration().model("my-mod").category("violence", 0.9).replyFlagged(true);
```

Gemini (the model is part of the path; routes use the SDK's default API version `v1`, pass `"v1beta"` as the second argument for older SDKs or LangChain4j):

```ts
// new GoogleGenAI({ apiKey: "test", httpOptions: { baseUrl: mokksy.baseUrl } })
await mokksy.gemini("gemini-2.0-flash").topK(40).systemMessageContains("pirate").finishReason("MAX_TOKENS").replyText("Arr");
await mokksy.gemini("gemini-2.0-flash").replyStream(["1", "2", "3"]);
await mokksy.gemini("gemini-2.0-flash").toolCall("get_weather", { city: "Tallinn" }).replyToolCalls();
await mokksy.gemini("gemini-tools").toolResult("get_weather").replyText("It is sunny.");
await mokksy.gemini("gemini-blocked").replyBlocked("SAFETY"); // no candidates; promptFeedback has the block reason
await mokksy.gemini("gemini-2.0-flash").replyTokenCount(1234); // countTokens
await mokksy.geminiEmbed("gemini-embedding-001").taskType("RETRIEVAL_QUERY").replyEmbeddings([0.25, 0.5]);
// Vertex AI: the same builders on the project routes, `v1beta1` by default
await mokksy.gemini("gemini-2.0-flash", undefined, { project: "p", location: "us-central1" }).replyText("Arr");
```

Ollama (`new Ollama({ host: mokksy.baseUrl })`; `replyText` answers `stream: false`, the SDK default; `replyStream` answers `stream: true` or omitted):

```ts
await mokksy.ollamaChat().model("llama3").toolCall("get_weather", { city: "Tallinn" }).replyToolCalls();
await mokksy.ollamaChat().model("llama3").replyStream(["1", "2", "3"]);
await mokksy.ollamaGenerate().model("llama3").promptContains("hi").replyText("Hello!");
await mokksy.ollamaEmbed().model("embed").replyEmbeddings([0.25, 0.5]);
```

Tests that share a server can each take a scope, with private stubs and a private request log:

```ts
const scope = mokksy.scope();
const hello = await scope.openaiChat().replyText("Hello"); // a RegisteredStub
// point the OpenAI SDK at `${scope.baseUrl}/v1`
await hello.verify({ times: 1 }); // throws an AssertionError listing near misses
(await hello.requests())[0].body("/messages/0/content"); // what that stub received
await scope.reset();
```

For an explicit remote connection, use `await MokksyClient.connect(url)`. For tests that can run locally or remotely,
use `await MokksyClient.open()`. It connects to `MOKKSY_URL` when set and otherwise starts a local process
using `MOKKSY_BIN` or the executable on `PATH`. Pass `{ url, binary }` to override those settings individually.
Call `await mokksy.close()` to stop a process that `open()` started.

Run the tests and examples from the repository root with `make ts-test` (Node 22.18+; Rust toolchain).

The package ships compiled JavaScript and type declarations in `dist/` (built by `npm run build -w mokksy`, which
`npm pack` and `npm run test:package` run first; tests and examples use the source), so it imports from plain Node 22.18+ once installed from npm. `npm run test:package -w mokksy`
builds, packs the tarball, installs it in a temp directory and imports and typechecks it. The package is ESM-only.
