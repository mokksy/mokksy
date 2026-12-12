import { Stub, type Fields, type StubRegistry } from "./stub.ts";

/** Gemini `generateContent` and `streamGenerateContent`; the model is part of the path. */
export class GeminiStub extends Stub {
  #model: string;
  #finish: Fields = {};
  #functionCalls: object[] = [];

  constructor(client: StubRegistry, path: string, model: string) {
    super(client, path);
    this.#model = model;
  }

  temperature(v: number) { return this.matchNear("/generationConfig/temperature", v); }
  topP(v: number) { return this.matchNear("/generationConfig/topP", v); }
  topK(v: number) { return this.matchNear("/generationConfig/topK", v); }
  seed(v: number) { return this.matchEquals("/generationConfig/seed", v); }
  maxOutputTokens(v: number) { return this.matchEquals("/generationConfig/maxOutputTokens", v); }
  systemMessageContains(text: string) { return this.matchContains("/systemInstruction", text); }
  userMessageContains(text: string) { return this.matchContains("/contents/[role=user]/parts", text); }
  /** `STOP` by default; any other `FinishReason` name, e.g. `MAX_TOKENS`. */
  finishReason(v: string) { this.#finish = { finishReason: v }; return this; }

  /** Adds a function call to the reply (`args` is an object); a stream sends it in its final chunk. */
  functionCall(name: string, args: object) { this.#functionCalls.push({ name, args }); return this; }

  replyText(text: string) {
    return this.reply("gemini.generate", { text, ...this.#options() }, ":generateContent");
  }
  /** Replies with the function calls and no text. For a stream, use `replyStream([])`. */
  replyFunctionCalls() {
    return this.reply("gemini.generate", this.#options(), ":generateContent");
  }
  /** Answers `generateContent`. */
  override replyError(status: number, body: string, contentType = "application/json") {
    return this.reply("raw", { status, body, contentType }, ":generateContent");
  }
  /** The server appends an empty-text chunk that carries the finish reason. */
  replyStream(chunks: string[]) {
    return this.reply("gemini.generate.stream", { chunks, ...this.#options() }, ":streamGenerateContent");
  }

  #options(): Fields {
    return { model: this.#model, ...this.#finish, ...(this.#functionCalls.length > 0 && { functionCalls: [...this.#functionCalls] }) };
  }
}
