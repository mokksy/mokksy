# @mokksy/mokksy

[Mokksy](https://mokksy.dev) is a mock server for LLM and agent APIs with real SSE streaming. Test OpenAI, Anthropic,
Gemini, Ollama, MCP and A2A integrations locally, without API keys or calls to the real service. This package starts the
server and registers stubs from TypeScript and Node.js.

```shell
npm install --save-dev @mokksy/mokksy
```

## Example

With the official [`openai`](https://www.npmjs.com/package/openai) SDK, which you install separately:

```shell
npm install --save-dev openai
```

```ts
import OpenAI from "openai";
import { Mokksy } from "@mokksy/mokksy";

const mokksy = await Mokksy.open();
await mokksy.openai.chat().userMessageContains("hello").replyStream(["Hi ", "there"]);

const openai = new OpenAI({ baseURL: `${mokksy.baseUrl}/v1`, apiKey: "test-key" });
const stream = await openai.chat.completions.create({
  model: "gpt-6-luna",
  messages: [{ role: "user", content: "hello" }],
  stream: true,
});
for await (const chunk of stream) process.stdout.write(chunk.choices[0]?.delta.content ?? "");

await mokksy.close();
```

`Mokksy.open()` connects to `MOKKSY_URL` when set. Otherwise it starts a local server from `MOKKSY_BIN`, the
bundled binary, or `mokksy` on `PATH`, in that order. Pass `{ url, binary }` to override. `Mokksy.start()` always starts a
local server, and `Mokksy.connect(url)` always connects. Closing the handle stops only a server it started.

## Stubs

A stub reads in one order: where (`openai.chat()`, `get(path)`), which requests (matchers, in any order, all optional),
then a `reply*` call, which registers it and returns a `RegisteredStub`.

```ts
import { Match } from "@mokksy/mokksy";

// plain HTTP: get, post, put, patch, delete, head, options
await mokksy.get("/accounts/42").replyJson({ id: "42" });
await mokksy.post("/orders").body("/total", Match.near(9.99)).query("dryRun", "true").replyStatus(204);

// a rate limit on the first call, then the answer
const tallinn = () => mokksy.openai.chat().model("gpt-4o").userMessageContains("Tallinn");
await tallinn().once().replyError(429, { message: "Slow down", retryAfterMs: 1_000 });
const answer = await tallinn().replyText("Snowy", { delayMs: 50 });
// ...the code under test calls twice...
await answer.verify(1); // also: verifyAtLeast, verifyNever, requests, awaitRequests, remove
```

`replyError` of a provider stub builds the provider's own body. For another body, such as an OpenAI `code`, use
`post(path)` with at least as many conditions as the competing reply has, counting the `stream` condition a chat reply
adds by itself. `.body("/stream", false)` matches only a request that sends the flag, which the OpenAI SDK omits:

```ts
await mokksy.post("/v1/chat/completions").body("/model", "gpt-4o").body("/messages/0/role", "user")
  .replyError(400, { json: { error: { message: "too long", code: "context_length_exceeded" } } });
```

`body(pointer, value)` requires equality; `Match.contains`, `Match.matches` and `Match.near` express the rest.

A `scope()` has stubs and a request log of its own. Closing it removes them, and fails if a builder was neither extended
nor answered, naming the line that created it:

```ts
await using scope = mokksy.scope();
await scope.openai.chat().replyText("Hello");
```

## WebSockets

WebSocket messaging is experimental. `webSocket(path).onOpen()` scripts what the server sends first,
`webSocket(path).onMessage()` answers messages, and `awaitConnection(timeout)` of the `onOpen` stub drives an open socket from the
test:

```ts
import { StreamScript } from "@mokksy/mokksy";

const realtime = await mokksy.webSocket("/realtime").onOpen().reply(new StreamScript().send({ type: "session.created" }));
const reply = await mokksy.webSocket("/realtime").onMessage()
  .body("/type", "response.create")
  .reply(new StreamScript().send({ type: "response.done" }));
// ...the code under test connects and sends a message...
const connection = await realtime.awaitConnection(5_000);
(await connection.awaitMessage()).body("/type"); // "response.create"; .binary is false for a text frame
await reply.verify(1);
await connection.close(1000, "done"); // also: send, sendBytes, abort
```

## Requirements

Node.js 22.18 or later. The package is ESM-only and includes the server binary for Linux (x86_64, aarch64), macOS
(aarch64) and Windows (x86_64). On other platforms, set `MOKKSY_BIN` or put `mokksy` on `PATH`.

## Links

- [Quick start](https://mokksy.dev/docs/mokksy/quick-start/)
- [Mocking LLM and agent APIs](https://mokksy.dev/docs/ai/)
- [TypeScript guide](https://github.com/mokksy/mokksy/tree/main/typescript#readme)
- [Source and issues](https://github.com/mokksy/mokksy)

License: [Apache-2.0](https://github.com/mokksy/mokksy/blob/main/LICENSE)
