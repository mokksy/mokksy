// snips-start: ts_home_openai_chat_completion
import { MokksyClient, MokksyServer } from "@mokksy/mokksy";
import OpenAI from "openai";

const server = await MokksyServer.start();
const mokksy = new MokksyClient(server.baseUrl);

await mokksy.openaiChat()
  .model("gpt-6-luna")
  .userMessageContains("say 'Hello!'")
  .replyText("Hello!");

const client = new OpenAI({
  apiKey: "test-key",
  baseURL: `${mokksy.baseUrl}/v1`,
});
const result = await client.chat.completions.create({
  model: "gpt-6-luna",
  messages: [{ role: "user", content: "Just say 'Hello!'" }],
});
console.log(result.choices[0].message.content); // Hello!
await server.close();
// snips-end: ts_home_openai_chat_completion
