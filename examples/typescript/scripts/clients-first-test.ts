// snips-start: ts_clients_first
import { Mokksy } from "@mokksy/mokksy";

const mokksy = await Mokksy.start();

await mokksy.openai.chat().model("gpt-6-luna").userMessageContains("hello").replyText("Hi there");

// Point the OpenAI SDK at `${mokksy.baseUrl}/v1` and run your code.

await mokksy.verifyNoUnexpectedRequests();
await mokksy.close();
// snips-end: ts_clients_first
