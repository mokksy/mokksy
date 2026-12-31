// snips-start: ts_home_streaming_response
import { Mokksy } from "@mokksy/mokksy";

const mokksy = await Mokksy.start();

await mokksy.register({
  method: "GET",
  path: "/stream",
  reply: {
    kind: "stream", framing: "raw",
    steps: [{ action: "send", data: "Hello" }, { action: "send", data: " World", delayMs: 50 }],
  },
});

const response = await fetch(`${mokksy.baseUrl}/stream`);
for await (const chunk of response.body!.pipeThrough(new TextDecoderStream())) {
  process.stdout.write(chunk); // Hello World
}
await mokksy.close();
// snips-end: ts_home_streaming_response
