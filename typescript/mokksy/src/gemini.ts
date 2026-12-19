import { Stub, type Fields, type StubRegistry } from "./stub.ts";

type JsonValue = null | boolean | number | string | readonly JsonValue[] | JsonObject;
type JsonObject = { readonly [key: string]: JsonValue };

export type GeminiFunctionCall = { readonly name: string; readonly args?: JsonObject };
/** A Gemini `Part`, sent as given, e.g. `{ inlineData: { mimeType, data } }`. */
export type GeminiPart = JsonObject;
/** `usageMetadata` fields that replace the computed counts; the total is recomputed unless set. */
export type GeminiUsage = {
  readonly promptTokenCount?: number;
  readonly candidatesTokenCount?: number;
  readonly cachedContentTokenCount?: number;
  readonly thoughtsTokenCount?: number;
  readonly toolUsePromptTokenCount?: number;
  readonly totalTokenCount?: number;
};
/** Selects the Vertex AI routes. */
export type GeminiVertex = { readonly project: string; readonly location: string };
type ReplyOptions = { readonly functionCalls?: readonly GeminiFunctionCall[]; readonly parts?: readonly GeminiPart[] };

const wire = (calls: readonly GeminiFunctionCall[]) => calls.map(({ name, args }) => ({ name, arguments: args }));
const content = ({ functionCalls, parts }: ReplyOptions) => ({
  ...(functionCalls && { toolCalls: wire(functionCalls) }),
  ...(parts && { parts }),
});

/** The route of `model`; `apiVersion` defaults to the official SDK's: `v1`, or `v1beta1` on Vertex AI. */
export function geminiPath(model: string, apiVersion?: string, vertex?: GeminiVertex): string {
  const resource = vertex ? `/projects/${vertex.project}/locations/${vertex.location}/publishers/google` : "";
  return `/${apiVersion ?? (vertex ? "v1beta1" : "v1")}${resource}/models/${model}`;
}

/** Gemini `generateContent`, `streamGenerateContent` and `countTokens`; the model is part of the path. */
export class GeminiStub extends Stub {
  #model: string;
  #finish: Fields = {};
  #usage: Fields = {};
  #ratings: { category: string; probability: string }[] = [];
  #toolCalls: GeminiFunctionCall[] = [];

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
  /** The history holds a result of the function `name`. It stays there on later turns, so consider `once()`. */
  toolResult(name: string) { return this.matchEquals("/contents/*/parts/*/functionResponse/name", name); }
  /** The history holds a function result containing `text`. */
  toolResultContains(text: string) { return this.matchContains("/contents/*/parts/*/functionResponse/response", text); }
  /** `STOP` by default; any other `FinishReason` name, e.g. `MAX_TOKENS`. */
  finishReason(v: string) { this.#finish = { finishReason: v }; return this; }
  usage(usage: GeminiUsage) { this.#usage = { usage }; return this; }
  /** Adds a `SafetyRating` to the candidate, or to `promptFeedback` of a blocked prompt. */
  safetyRating(category: string, probability: string) { this.#ratings.push({ category, probability }); return this; }

  /** Adds a function call to the reply. */
  toolCall(name: string, args: JsonObject) { this.#toolCalls.push({ name, args }); return this; }

  replyText(text: string, options: ReplyOptions = {}) {
    return this.#generate({ text, ...content(options) });
  }
  /** Replies with the calls added by `toolCall` and no text. For a stream, use `replyStream([])`. */
  replyToolCalls() { return this.#generate({}); }
  /** Replies with one or more function calls. */
  replyFunctionCalls(first: GeminiFunctionCall, ...rest: GeminiFunctionCall[]) {
    return this.#generate({ toolCalls: wire([first, ...rest]) });
  }
  /** Replies with raw `Part` objects. */
  replyParts(first: GeminiPart, ...rest: GeminiPart[]) {
    return this.#generate({ parts: [first, ...rest] });
  }
  /** Blocks the prompt: no candidates, only `promptFeedback.blockReason`, e.g. `SAFETY`. */
  replyBlocked(blockReason: string) {
    return this.#generate({ blockReason });
  }
  /** Answers `countTokens`. */
  replyTokenCount(totalTokens: number, cachedContentTokenCount?: number) {
    return this.reply("raw", { body: JSON.stringify({ totalTokens, cachedContentTokenCount }) }, ":countTokens");
  }
  /** Answers `generateContent` and its stream; priority 1 wins against an equally specific reply. */
  override replyError(status: number, body: string, contentType = "application/json") {
    this.suffixIsRegex = true; // only this reply: an exact path ranks above a regex one
    try {
      return this.reply("raw", {
        ...(status !== 200 && { status }), body, ...(contentType !== "application/json" && { contentType }),
      }, ":(generateContent|streamGenerateContent)", [], 1);
    } finally {
      this.suffixIsRegex = false;
    }
  }
  /** The final frame carries the finish reason, any function calls and any parts. */
  replyStream(chunks: readonly string[], options: ReplyOptions = {}) {
    return this.#stream({ chunks, ...content(options) });
  }
  /** `replyBlocked` for `streamGenerateContent`. */
  replyBlockedStream(blockReason: string) {
    return this.#stream({ blockReason });
  }

  #generate(fields: Fields) {
    return this.reply("gemini.generate", this.#withOptions(fields), ":generateContent");
  }

  #stream(fields: Fields) {
    return this.reply("gemini.generate.stream", this.#withOptions(fields), ":streamGenerateContent");
  }

  /** `fields` plus what every reply of the builder carries; calls added by `toolCall` go before those of the reply. */
  #withOptions(fields: Fields): Fields {
    const calls = [...wire(this.#toolCalls), ...((fields.toolCalls as object[] | undefined) ?? [])];
    return { ...fields, ...this.#options(), ...(calls.length > 0 && { toolCalls: calls }) };
  }

  #options(): Fields {
    return {
      model: this.#model, ...this.#finish, ...this.#usage,
      ...(this.#ratings.length > 0 && { safetyRatings: this.#ratings }),
    };
  }
}

const EMBED_ROUTES = ":(embedContent|batchEmbedContents|predict)";

/** Gemini embeddings: one stub for `embedContent`, `batchEmbedContents` and Vertex AI `predict`. */
export class GeminiEmbedStub extends Stub {
  constructor(client: StubRegistry, path: string) {
    super(client, path);
    this.suffixIsRegex = true;
  }

  /** E.g. `RETRIEVAL_QUERY`. */
  taskType(v: string) { return this.matchEquals("/**/{taskType,task_type}", v); }
  outputDimensionality(v: number) { return this.matchEquals("/**/outputDimensionality", v); }
  /** Some input contains `text`. */
  inputContains(text: string) { return this.matchContains("/**/{parts,instances}/*/{text,content}", text); }

  /** One vector per input, in order. */
  replyEmbeddings(first: number[], ...rest: number[][]) {
    return this.reply("gemini.embed", { embeddings: [first, ...rest] }, EMBED_ROUTES);
  }

  /** Priority 1 wins against an equally specific reply. */
  override replyError(status: number, body: string, contentType = "application/json") {
    return this.reply("raw", {
      ...(status !== 200 && { status }), body, ...(contentType !== "application/json" && { contentType }),
    }, EMBED_ROUTES, [], 1);
  }
}
