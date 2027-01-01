# Mokksy for TypeScript

- [`mokksy/`](mokksy/): `Mokksy` starts or reaches a `mokksy` server and registers stubs on it: plain HTTP, streams,
  WebSockets, OpenAI, Anthropic, Gemini, Ollama, MCP and A2A.
- [`examples/`](examples/): the official OpenAI, Anthropic, Gemini, Ollama, MCP and A2A (`@a2a-js/sdk`) SDKs against the mock; they are the
  conformance tests.

```ts
import { Mokksy } from "@mokksy/mokksy";

const mokksy = await Mokksy.start(); // MOKKSY_BIN, the bundled binary, or mokksy on PATH

await mokksy.openai.chat().userMessageContains("hello").replyText("Hi there");
// point the OpenAI SDK at `${mokksy.baseUrl}/v1`
await mokksy.close();
```

Every chat endpoint takes `reply`, `replyText`, `replyStream` and `replyError`. To make the model ask for a tool:

```ts
await mokksy.openai.chat().userMessageContains("weather")
  .reply({ toolCall: { name: "get_weather", arguments: { city: "Tallinn" } } });
await mokksy.anthropic.messages().replyStream(["Let me check"], { toolCall: { name: "get_weather" }, chunkDelayMs: 20 });
await mokksy.openai.chat().model("busy").replyError(429, { message: "Slow down", retryAfterMs: 2_000 });
```

`replyError` makes the server build the provider's own error body, has priority 1, and so wins against an equal reply.

Responses, embeddings and moderation:

```ts
await mokksy.openai.responses().model("gpt-6-luna").instructionsContains("pirate").replyText("Arr!");
await mokksy.openai.responses().model("gpt-6-luna").replyStream(["Ar", "r!"]);
await mokksy.openai.embeddings().model("my-embed").replyEmbeddings([0.25, 0.5]);
await mokksy.openai.moderations().model("my-mod").reply({ flagged: true, category: { name: "violence", score: 0.9 } });
```

Gemini (the model is part of the path; routes use the SDK's default API version `v1`, pass `"v1beta"` to
`generateContent` for older SDKs or LangChain4j):

```ts
// new GoogleGenAI({ apiKey: "test", httpOptions: { baseUrl: mokksy.baseUrl } })
const gemini = () => mokksy.gemini.generateContent().model("gemini-2.0-flash");
await gemini().topK(40).systemMessageContains("pirate").replyText("Arr", { finishReason: "MAX_TOKENS" });
await gemini().replyStream(["1", "2", "3"]);
await gemini().reply({ toolCall: { name: "get_weather", arguments: { city: "Tallinn" } } });
await gemini().toolResult("get_weather").replyText("It is sunny.");
await mokksy.gemini.generateContent().model("gemini-blocked").reply({ blockReason: "SAFETY" }); // no candidates
await mokksy.gemini.countTokens().model("gemini-2.0-flash").reply(1234);
await mokksy.gemini.embedContent().model("gemini-embedding-001").taskType("RETRIEVAL_QUERY").replyEmbeddings([0.25, 0.5]);
// Vertex AI: the same builders on the project routes, `v1beta1` by default
await mokksy.gemini.vertex("p", "us-central1").generateContent().replyText("Arr");
```

Ollama (`new Ollama({ host: mokksy.baseUrl })`; `reply` and `replyText` answer `stream: false`, the SDK default;
`replyStream` answers `stream: true` or omitted):

```ts
await mokksy.ollama.chat().model("llama3").reply({ toolCall: { name: "get_weather", arguments: { city: "Tallinn" } } });
await mokksy.ollama.chat().model("llama3").replyStream(["1", "2", "3"]);
await mokksy.ollama.generate().model("llama3").promptContains("hi").replyText("Hello!");
await mokksy.ollama.embed().model("embed").replyEmbeddings([0.25, 0.5]);
```

MCP, A2A, plain HTTP and raw streams:

```ts
await mokksy.mcp().method("tools/call").toolName("weather").replyToolText("Sunny", { delayMs: 10 });
await mokksy.a2a().method("GetTask").replyRpcError(-32001, "Task not found");
await mokksy.get("/ping").replyText("pong");
await mokksy.stream("/download").replyScript(new StreamScript({ chunkDelayMs: 50 }).send("part").abort());
```

Server-sent events have their own stub. `sse(path)` matches any HTTP method, and its script takes event names, IDs,
retry times, comments and raw bytes. `replyLive` returns a stub whose connections the test drives:

```ts
await mokksy.sse("/events").replyScript(new SseScript().comment("keep-alive").send({ n: 1 }, { event: "delta", id: "1" }));

const live = await mokksy.sse("/live").replyLive();
const events = await live.awaitConnection(5_000); // once the client under test has connected
await events.send("hello", { id: "2" });
await events.close();
```

Tests that share a server can each take a scope, with private stubs and a private request log:

```ts
const scope = mokksy.scope(); // a MokksyScope
const hello = await scope.openai.chat().replyText("Hello"); // a RegisteredStub
// point the OpenAI SDK at `${scope.baseUrl}/v1`
await hello.verify(1); // throws an AssertionError listing near misses
(await hello.requests())[0].body("/messages/0/content"); // what that stub received
await scope.close();
```

For an explicit remote connection, use `await Mokksy.connect(url)`. For tests that can run locally or remotely,
use `await Mokksy.open()`. It connects to `MOKKSY_URL` when set and otherwise starts a local process
using `MOKKSY_BIN` or the executable on `PATH`. Pass `{ url, binary }` to override those settings individually.
Call `await mokksy.close()` to stop a process that `start()` or `open()` started.

Run the tests and examples from the repository root with `make ts-test` (Node 22.18+; Rust toolchain).

The package ships compiled JavaScript and type declarations in `dist/` (built by `npm run build -w mokksy`, which
`npm pack` and `npm run test:package` run first; tests and examples use the source), so it imports from plain Node 22.18+ once installed from npm. `npm run test:package -w mokksy`
builds, packs the tarball, installs it in a temp directory and imports and typechecks it. The package is ESM-only.
