import { ChatStub, ProviderStub, type ChatApi, type ChatContent, type ChatOptions } from "./chat.ts";
import type { JsonObject } from "./journal.ts";
import { Match } from "./match.ts";
import {
  defined, embeddingsArgs, requireCount, requireInteger, toList, toolCallsOf,
  type AtLeastOne, type OneOrMany, type ProviderError, type ReplyOptions, type StreamOptions,
} from "./reply.ts";
import type { RegisteredStub, Route, StubRegistry } from "./stub.ts";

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
/** A `SafetyRating` of the candidate, or of `promptFeedback` of a blocked prompt. */
export type GeminiSafetyRating = { category: string; probability: string };
/** Selects the Vertex AI routes. */
export type GeminiVertex = { readonly project: string; readonly location: string };

export type GeminiOptions = ChatOptions & {
  usage?: GeminiUsage;
  safetyRating?: OneOrMany<GeminiSafetyRating>;
};
type GeminiContent = ChatContent & {
  /** Raw `Part` objects, sent before the text, e.g. `inlineData` or a `thoughtSignature`. */
  part: OneOrMany<GeminiPart>;
};
/** A blocked prompt: no candidates, so no content; `promptFeedback.blockReason` is set, e.g. `SAFETY`. */
type Blocked = { blockReason: string; text?: never; toolCall?: never; part?: never };
export type GeminiReply = GeminiOptions & (AtLeastOne<GeminiContent> & { blockReason?: never } | Blocked);
export type GeminiTextOptions = GeminiOptions & Partial<Pick<GeminiContent, "toolCall" | "part">>;
export type GeminiStreamOptions = GeminiTextOptions & StreamOptions & { blockReason?: never };
/** For `replyStream([], ..)`. */
export type GeminiBlockedStreamOptions = GeminiOptions & StreamOptions & Blocked;

const escape = (text: string) => text.replace(/[.*+?^${}()|[\]\\]/g, "\\$&");

/** The route of `verb` under `.../models/`, on any model unless one is given; a `(a|b)` verb answers either. */
function route(models: string, model: string | undefined, verb: string): Route {
  if (model !== undefined && !verb.startsWith("(")) return { path: `${models}${model}:${verb}` };
  return { path: `${escape(models)}${model === undefined ? "[^/:]+" : escape(model)}:${verb}`, pathIsRegex: true };
}

/** Gemini `generateContent` and `streamGenerateContent`; the model is part of the path. */
export class GeminiStub extends ChatStub<GeminiReply, GeminiTextOptions, GeminiStreamOptions>
  implements ChatApi {
  protected readonly provider = "gemini";
  protected readonly kind = "gemini.generate";
  protected readonly paths = {
    temperature: "/generationConfig/temperature", topP: "/generationConfig/topP",
    maxOutputTokens: "/generationConfig/maxOutputTokens", userMessage: "/contents/[role=user]/parts",
    systemMessage: "/systemInstruction", toolResult: "/contents/*/parts/*/functionResponse/response",
  };
  private readonly modelName?: string;

  /** `models` is the route up to the model name, such as `/v1/models/`. */
  constructor(registry: StubRegistry, models: string) { super(registry, models); }

  /** The model of the route, also the model version of the reply; any model unless set. */
  override model(name: string): this { return this.copy({ modelName: name }); }
  topK(v: number) { return this.only("/generationConfig/topK", Match.near(v)); }
  seed(v: number) {
    requireInteger(v, "seed");
    return this.only("/generationConfig/seed", v);
  }
  /** The history holds a result of the function `name`. It stays there on later turns, so consider `once()`. */
  toolResult(name: string) { return this.body("/contents/*/parts/*/functionResponse/name", name); }

  override replyStream(chunks: readonly [], options: GeminiBlockedStreamOptions): Promise<RegisteredStub>;
  override replyStream(chunks: readonly string[], options?: GeminiStreamOptions): Promise<RegisteredStub>;
  override replyStream(chunks: readonly string[], options?: GeminiStreamOptions | GeminiBlockedStreamOptions) {
    return this.generate(true, { chunks, ...options });
  }

  override replyError(status: number, error: ProviderError) {
    return this.fail(status, error, route(this.path, this.modelName, "(generateContent|streamGenerateContent)"));
  }

  protected override async generate(stream: boolean, reply: object): Promise<RegisteredStub> {
    const { toolCall, part, safetyRating, ...fields } = reply as Partial<GeminiContent> & GeminiOptions;
    for (const [name, count] of Object.entries(fields.usage ?? {})) requireCount(count, name);
    return this.answer(stream ? "gemini.generate.stream" : "gemini.generate", defined({
      ...fields, model: this.modelName, toolCalls: toolCallsOf(toolCall), parts: toList(part), safetyRatings: toList(safetyRating),
    }), route(this.path, this.modelName, stream ? "streamGenerateContent" : "generateContent"));
  }
}

/** A Gemini endpoint other than generation, on the model in its path. */
abstract class GeminiModelStub extends ProviderStub {
  protected readonly provider = "gemini";
  /** The verb after the model, or several as `(a|b)`. */
  protected abstract readonly verbs: string;
  private readonly modelName?: string;

  constructor(registry: StubRegistry, models: string) { super(registry, models); }

  model(name: string): this { return this.copy({ modelName: name }); }
  override replyError(status: number, error: ProviderError) { return this.fail(status, error, this.modelRoute()); }
  protected modelRoute(): Route { return route(this.path, this.modelName, this.verbs); }
}

/** Gemini embeddings: one stub for `embedContent`, `batchEmbedContents` and Vertex AI `predict`. */
export class GeminiEmbedStub extends GeminiModelStub {
  protected readonly verbs = "(embedContent|batchEmbedContents|predict)";

  /** E.g. `RETRIEVAL_QUERY`. */
  taskType(v: string) { return this.only("/**/{taskType,task_type}", v); }
  outputDimensionality(v: number) {
    requireInteger(v, "outputDimensionality");
    return this.only("/**/outputDimensionality", v);
  }
  /** Some input contains `text`. */
  inputContains(text: string) { return this.body("/**/{parts,instances}/*/{text,content}", Match.contains(text)); }

  /** One vector per input, in order. */
  replyEmbeddings(...args: [first: number[], ...rest: number[][]]
    | [first: number[], ...rest: number[][], options: ReplyOptions]): Promise<RegisteredStub> {
    const [embeddings, options] = embeddingsArgs(args);
    return this.answer("gemini.embed", { ...options, embeddings }, this.modelRoute());
  }
}

/** Gemini `countTokens`. */
export class GeminiCountTokensStub extends GeminiModelStub {
  protected readonly verbs = "countTokens";

  async reply(totalTokens: number, cachedContentTokenCount?: number, options?: ReplyOptions): Promise<RegisteredStub> {
    requireCount(totalTokens, "totalTokens");
    if (cachedContentTokenCount !== undefined) requireCount(cachedContentTokenCount, "cachedContentTokenCount");
    const body = JSON.stringify({ totalTokens, cachedContentTokenCount });
    return this.answer("raw", { ...options, body }, this.modelRoute());
  }
}

/**
 * The Gemini endpoints, `mokksy.gemini`: the Developer API, or Vertex AI after `vertex`. `apiVersion` is the SDK's,
 * `v1` by default, or `v1beta1` on Vertex AI. A subclass returns its own stubs by overriding these methods.
 */
export class Gemini {
  protected readonly registry: StubRegistry;
  protected readonly target?: GeminiVertex;

  constructor(registry: StubRegistry, target?: GeminiVertex) {
    this.registry = registry;
    this.target = target;
  }

  vertex(project: string, location: string): this {
    return new (this.constructor as new (registry: StubRegistry, target: GeminiVertex) => this)(this.registry, { project, location });
  }

  generateContent(apiVersion?: string): GeminiStub { return new GeminiStub(this.registry, this.models(apiVersion)); }
  embedContent(apiVersion?: string): GeminiEmbedStub { return new GeminiEmbedStub(this.registry, this.models(apiVersion)); }
  countTokens(apiVersion?: string): GeminiCountTokensStub {
    return new GeminiCountTokensStub(this.registry, this.models(apiVersion));
  }

  /** The route up to the model name. */
  protected models(apiVersion?: string): string {
    const vertex = this.target;
    const resource = vertex ? `/projects/${vertex.project}/locations/${vertex.location}/publishers/google` : "";
    return `/${apiVersion ?? (vertex ? "v1beta1" : "v1")}${resource}/models/`;
  }
}
