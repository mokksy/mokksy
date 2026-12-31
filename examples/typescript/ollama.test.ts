import { after, test } from "node:test";
import { Mokksy, MokksyServer } from "@mokksy/mokksy";

const server = await MokksyServer.start();
const mokksy = new Mokksy(server.baseUrl);
after(() => server.close());

test("Ollama stubs", async () => {
  // [SRV-86, CLIENT-20]
// snips-start: ts_ollama_chat
await mokksy.ollama.chat()
  .model("llama3")
  .userMessageContains("say hello")
  .replyText("Hello!");
// snips-end: ts_ollama_chat

// snips-start: ts_ollama_generate
await mokksy.ollama.generate().model("llama3").promptContains("sky").replyText("Blue");
// snips-end: ts_ollama_generate

// snips-start: ts_ollama_stream
await mokksy.ollama.chat()
  .body("/stream", true)
  .userMessageContains("count")
  .replyStream(["One", ", two", ", three"], { chunkDelayMs: 50 });
// snips-end: ts_ollama_stream

// snips-start: ts_ollama_embeddings
await mokksy.ollama.embed().model("all-minilm").replyEmbeddings([0.1, 0.2]);
// snips-end: ts_ollama_embeddings
});
