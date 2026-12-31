import type { ChatApi } from "./chat.ts";
import type { JsonObject } from "./journal.ts";
import { Stub, streamIs, type Fields, type StubRegistry } from "./stub.ts";

/** Ollama chat and generate: `replyText` answers `stream: false`, `replyStream` answers `stream: true` or omitted. */
abstract class OllamaStub extends Stub {
  private readonly kind: string;
  protected override errorPriority = 1;

  constructor(client: StubRegistry, path: string, kind: string) {
    super(client, path);
    this.kind = kind;
  }

  model(v: string) { return this.matchEquals("/model", v); }
  temperature(v: number) { return this.matchNear("/options/temperature", v); }
  topP(v: number) { return this.matchNear("/options/top_p", v); }
  topK(v: number) { return this.matchEquals("/options/top_k", v); }
  seed(v: number) { return this.matchEquals("/options/seed", v); }
  maxOutputTokens(v: number) { return this.matchEquals("/options/num_predict", v); }

  replyText(text: string) { return this.replyBuffered({ text }); }
  protected replyBuffered(fields: Fields) {
    return this.reply(this.kind, { ...fields, ...this.toolCallFields() }, "", [streamIs(false, true)]);
  }
  /** NDJSON: one line per chunk, then a final line with `done: true`. */
  replyStream(chunks: readonly string[]) {
    return this.reply(`${this.kind}.stream`, { chunks, ...this.toolCallFields() }, "", [streamIs(true, true)]);
  }
}

/** Ollama `/api/chat`. */
export class OllamaChatStub extends OllamaStub implements ChatApi {
  userMessageContains(text: string) { return this.matchContains("/messages/[role=user]/content", text); }
  systemMessageContains(text: string) { return this.matchContains("/messages/[role=system]/content", text); }
  /** The history holds a result of the tool `name`. */
  toolResult(name: string) { return this.matchEquals("/messages/[role=tool]/tool_name", name); }
  /** A tool result in the history contains `text`. */
  toolResultContains(text: string) { return this.matchContains("/messages/[role=tool]/content", text); }
  /** Adds a native tool call (`arguments` is an object); sent with the reply, or before the final line of a stream. */
  toolCall(name: string, args: JsonObject = {}, id?: string) { return this.addToolCall(name, args, id); }
  /** Answers only `stream: false`; for a stream, use `replyStream([])`. */
  async replyToolCalls() { this.requireToolCalls(); return this.replyBuffered({}); }
}

/** Ollama `/api/generate`. */
export class OllamaGenerateStub extends OllamaStub {
  promptContains(text: string) { return this.matchContains("/prompt", text); }
  systemContains(text: string) { return this.matchContains("/system", text); }
}

/** Ollama `/api/embed`. */
export class OllamaEmbedStub extends Stub {
  model(v: string) { return this.matchEquals("/model", v); }
  inputContains(text: string) { return this.matchContains("/input", text); }

  /** Replies with these vectors in order as `embeddings`. */
  replyEmbeddings(...vectors: number[][]) { return this.reply("ollama.embed", { embeddings: vectors }); }
}
