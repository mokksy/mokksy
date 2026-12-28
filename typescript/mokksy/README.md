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
import { MokksyClient } from "@mokksy/mokksy";

const mokksy = await MokksyClient.open();
await mokksy.openaiChat().userMessageContains("hello").replyStream(["Hi ", "there"]);

const openai = new OpenAI({ baseURL: `${mokksy.baseUrl}/v1`, apiKey: "test-key" });
const stream = await openai.chat.completions.create({
  model: "gpt-6-luna",
  messages: [{ role: "user", content: "hello" }],
  stream: true,
});
for await (const chunk of stream) process.stdout.write(chunk.choices[0]?.delta.content ?? "");

await mokksy.close();
```

`MokksyClient.open()` connects to `MOKKSY_URL` when set. Otherwise it starts a local server from `MOKKSY_BIN`, the
bundled binary, or `mokksy` on `PATH`, in that order. Pass `{ url, binary }` to override. Closing the client stops only
a server it started.

## WebSockets

`webSocket(path)` scripts what the server sends and `webSocketMessage(path)` answers messages;
`awaitWebSocket(path, timeout)` drives an open socket from the test:

```ts
import { StreamScript } from "@mokksy/mokksy";

await mokksy.webSocket("/realtime").onOpen(new StreamScript().chunk({ type: "session.created" })).replyWebSocket();
const reply = await mokksy.webSocketMessage("/realtime")
  .matchEquals("/type", "response.create")
  .replyMessages(new StreamScript().chunk({ type: "response.done" }));
// ...the code under test connects and sends a message...
const connection = await mokksy.awaitWebSocket("/realtime", 5_000);
(await connection.awaitMessage()).body("/type"); // "response.create"; .binary is false for a text frame
await reply.verify({ times: 1 });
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
