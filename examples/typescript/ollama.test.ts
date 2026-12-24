import { after, test } from "node:test";
import { MokksyClient, MokksyServer } from "@mokksy/mokksy";

const server = await MokksyServer.start();
const mokksy = new MokksyClient(server.baseUrl);
after(() => server.close());

test("Ollama stubs", async () => {
  // [SRV-86, CLIENT-20]
// snips-start: ts_ollama_chat
await mokksy.ollamaChat()
  .model("llama3")
  .userMessageContains("say hello")
  .replyText("Hello!");
// snips-end: ts_ollama_chat

// snips-start: ts_ollama_generate
await mokksy.ollamaGenerate().model("llama3").promptContains("sky").replyText("Blue");
// snips-end: ts_ollama_generate

// snips-start: ts_ollama_stream
await mokksy.ollamaChat()
  .matchEquals("/stream", true)
  .userMessageContains("count")
  .delayBetweenChunks(50)
  .replyStream(["One", ", two", ", three"]);
// snips-end: ts_ollama_stream

// snips-start: ts_ollama_embeddings
await mokksy.ollamaEmbed().model("all-minilm").replyEmbeddings([0.1, 0.2]);
// snips-end: ts_ollama_embeddings
});
