import type { ChatApi } from "./chat.ts";
import type { JsonObject } from "./journal.ts";
import { Stub, type Fields, type StubRegistry } from "./stub.ts";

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

/** The route of `model`; `apiVersion` defaults to the official SDK's: `v1`, or `v1beta1` on Vertex AI. */
export function geminiPath(model: string, apiVersion?: string, vertex?: GeminiVertex): string {
  const resource = vertex ? `/projects/${vertex.project}/locations/${vertex.location}/publishers/google` : "";
  return `/${apiVersion ?? (vertex ? "v1beta1" : "v1")}${resource}/models/${model}`;
}

/** Gemini `generateContent`, `streamGenerateContent` and `countTokens`; the model is part of the path. */
export class GeminiStub extends Stub implements ChatApi {
  private readonly model: string;
  private readonly finish: Fields = {};
  private readonly usageFields: Fields = {};
  private readonly ratings: readonly { category: string; probability: string }[] = [];
  private readonly parts: readonly GeminiPart[] = [];

  constructor(client: StubRegistry, path: string, model: string) {
    super(client, path);
    this.model = model;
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
  finishReason(v: string) { return this.copy({ finish: { finishReason: v } }); }
  usage(usage: GeminiUsage) { return this.copy({ usageFields: { usage } }); }
  /** Adds a `SafetyRating` to the candidate, or to `promptFeedback` of a blocked prompt. */
  safetyRating(category: string, probability: string) { return this.copy({ ratings: [...this.ratings, { category, probability }] }); }

  /** Adds a function call to the reply. */
  toolCall(name: string, args: JsonObject = {}, id?: string) { return this.addToolCall(name, args, id); }
  /** Adds a raw `Part` object, sent before the text, e.g. `inlineData` or a `thoughtSignature`. */
  part(part: GeminiPart) { return this.copy({ parts: [...this.parts, part] }); }

  replyText(text: string) { return this.generate({ text }); }
  async replyToolCalls() { this.requireToolCalls(); return this.generate({}); }
  /** Replies with the parts added by `part`; rejects if there are none. */
  async replyParts() {
    if (this.parts.length === 0) throw new Error("call part(...) before replyParts()");
    return this.generate({});
  }
  /** Blocks the prompt: no candidates; `promptFeedback.blockReason` is set, e.g. `SAFETY`. */
  replyBlocked(blockReason: string) {
    return this.generate({ blockReason });
  }
  /** Answers `countTokens`. */
  replyTokenCount(totalTokens: number, cachedContentTokenCount?: number) {
    return this.reply("raw", { body: JSON.stringify({ totalTokens, cachedContentTokenCount }) }, ":countTokens");
  }
  /** Answers `generateContent` and its stream; priority 1 wins against an equally specific reply. */
  override replyError(status: number, body: string, contentType = "application/json") {
    return this.reply("raw", {
      ...(status !== 200 && { status }), body, ...(contentType !== "application/json" && { contentType }),
    }, ":(generateContent|streamGenerateContent)", [], 1);
  }
  /** The final frame carries the finish reason, any function calls and any parts. */
  replyStream(chunks: readonly string[]) { return this.streamed({ chunks }); }
  /** `replyBlocked` for `streamGenerateContent`. */
  replyBlockedStream(blockReason: string) {
    return this.streamed({ blockReason });
  }

  private generate(fields: Fields) {
    return this.reply("gemini.generate", { ...fields, ...this.options() }, ":generateContent");
  }

  private streamed(fields: Fields) {
    return this.reply("gemini.generate.stream", { ...fields, ...this.options() }, ":streamGenerateContent");
  }

  private options(): Fields {
    return {
      model: this.model, ...this.finish, ...this.usageFields, ...this.toolCallFields(),
      ...(this.parts.length > 0 && { parts: this.parts }),
      ...(this.ratings.length > 0 && { safetyRatings: this.ratings }),
    };
  }
}

const EMBED_ROUTES = ":(embedContent|batchEmbedContents|predict)";

/** Gemini embeddings: one stub for `embedContent`, `batchEmbedContents` and Vertex AI `predict`. */
export class GeminiEmbedStub extends Stub {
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
