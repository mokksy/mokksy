// snips-start: ts_home_streaming_response
import { MokksyClient, MokksyServer } from "@mokksy/mokksy";

const server = await MokksyServer.start();
const mokksy = new MokksyClient(server.baseUrl);

await mokksy.register({
  method: "GET",
  path: "/stream",
  respond: {
    kind: "stream", framing: "raw",
    steps: [{ action: "chunk", data: "Hello" }, { action: "chunk", data: " World", delayMs: 50 }],
  },
});

const response = await fetch(`${mokksy.baseUrl}/stream`);
for await (const chunk of response.body!.pipeThrough(new TextDecoderStream())) {
  process.stdout.write(chunk); // Hello World
}
await server.close();
// snips-end: ts_home_streaming_response
