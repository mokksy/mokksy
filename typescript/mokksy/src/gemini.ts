import { Stub, type Fields, type StubRegistry } from "./stub.ts";

type JsonValue = null | boolean | number | string | readonly JsonValue[] | JsonObject;
type JsonObject = { readonly [key: string]: JsonValue };

export type GeminiFunctionCall = { readonly name: string; readonly args?: JsonObject };
type ReplyOptions = { readonly functionCalls?: readonly GeminiFunctionCall[] };

const wire = (calls: readonly GeminiFunctionCall[]) => calls.map(({ name, args }) => ({ name, arguments: args }));
const calls = ({ functionCalls }: ReplyOptions) => (functionCalls ? { toolCalls: wire(functionCalls) } : {});

/** Gemini `generateContent` and `streamGenerateContent`; the model is part of the path. */
export class GeminiStub extends Stub {
  #model: string;
  #finish: Fields = {};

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

  replyText(text: string, options: ReplyOptions = {}) {
    return this.reply("gemini.generate", { text, ...calls(options), ...this.#options() }, ":generateContent");
  }
  /** Replies with one or more function calls. */
  replyFunctionCalls(first: GeminiFunctionCall, ...rest: GeminiFunctionCall[]) {
    return this.reply("gemini.generate", { toolCalls: wire([first, ...rest]), ...this.#options() }, ":generateContent");
  }
  /** Answers `generateContent`; priority 1 wins against an equally specific reply. */
  override replyError(status: number, body: string, contentType = "application/json") {
    return this.reply("raw", {
      ...(status !== 200 && { status }), body, ...(contentType !== "application/json" && { contentType }),
    }, ":generateContent", [], 1);
  }
  /** The final frame carries the finish reason and any function calls. */
  replyStream(chunks: readonly string[], options: ReplyOptions = {}) {
    return this.reply("gemini.generate.stream", { chunks, ...calls(options), ...this.#options() }, ":streamGenerateContent");
  }

  #options(): Fields {
    return { model: this.#model, ...this.#finish };
  }
}
