// snips-start: ts_clients_first
import { Mokksy, MokksyServer } from "@mokksy/mokksy";

const server = await MokksyServer.start();
const mokksy = new Mokksy(server.baseUrl);

await mokksy.openai.chat().model("gpt-6-luna").userMessageContains("hello").replyText("Hi there");

// Point the OpenAI SDK at `${mokksy.baseUrl}/v1` and run your code.

await mokksy.verifyNoUnexpectedRequests();
await server.close();
// snips-end: ts_clients_first
