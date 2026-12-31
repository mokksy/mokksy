import { ChatStub, EmbedStub, GenerationStub, type ChatApi } from "./chat.ts";
import { Match } from "./match.ts";
import {
  requireInteger, type AtLeastOne, type FinishReason, type ProviderError, type ReplyOptions, type StreamOptions, type ToolCalls,
} from "./reply.ts";
import type { StubRegistry } from "./stub.ts";

/** Ollama's error body has no `type`. */
export type OllamaError = Omit<ProviderError, "type">;
export type OllamaOptions = ReplyOptions & { finishReason?: FinishReason };
export type OllamaGenerateReply = OllamaOptions & { text: string };
export type OllamaChatReply = OllamaOptions & AtLeastOne<{ text: string; toolCall: ToolCalls }>;
export type OllamaTextOptions = OllamaOptions & { toolCall?: ToolCalls };

const sampling = {
  temperature: "/options/temperature", topP: "/options/top_p", maxOutputTokens: "/options/num_predict",
};

function topK(v: number) {
  requireInteger(v, "topK");
  return ["/options/top_k", v] as const;
}

function seed(v: number) {
  requireInteger(v, "seed");
  return ["/options/seed", v] as const;
}

/** Ollama `/api/chat`: a buffered reply answers `stream: false`; `replyStream` answers `stream: true` or omitted. */
export class OllamaChatStub
  extends ChatStub<OllamaChatReply, OllamaTextOptions, OllamaTextOptions & StreamOptions, OllamaError>
  implements ChatApi {
  protected readonly provider = "ollama";
  protected readonly kind = "ollama.chat";
  protected override readonly streamsByDefault = true;
  protected readonly paths = {
    ...sampling, userMessage: "/messages/[role=user]/content", systemMessage: "/messages/[role=system]/content",
    toolResult: "/messages/[role=tool]/content",
  };

  constructor(registry: StubRegistry) { super(registry, "/api/chat"); }

  topK(v: number) { return this.only(...topK(v)); }
  seed(v: number) { return this.only(...seed(v)); }
  /** The history holds a result of the tool `name`. */
  toolResult(name: string) { return this.body("/messages/[role=tool]/tool_name", name); }
}

/** Ollama `/api/generate`; streams as {@link OllamaChatStub} does. */
export class OllamaGenerateStub
  extends GenerationStub<OllamaGenerateReply, OllamaOptions, OllamaOptions & StreamOptions, OllamaError> {
  protected readonly provider = "ollama";
  protected readonly kind = "ollama.generate";
  protected override readonly streamsByDefault = true;
  protected readonly paths = sampling;

  constructor(registry: StubRegistry) { super(registry, "/api/generate"); }

  topK(v: number) { return this.only(...topK(v)); }
  seed(v: number) { return this.only(...seed(v)); }
  promptContains(text: string) { return this.body("/prompt", Match.contains(text)); }
  systemContains(text: string) { return this.body("/system", Match.contains(text)); }
}

/** Ollama `/api/embed`: the vectors are `embeddings`. */
export class OllamaEmbedStub extends EmbedStub<OllamaError> {
  protected readonly provider = "ollama";
  protected readonly verb = "embed";

  constructor(registry: StubRegistry) { super(registry, "/api/embed"); }
}

/** The Ollama endpoints, `mokksy.ollama`. */
export const ollama = (registry: StubRegistry) => ({
  chat: () => new OllamaChatStub(registry),
  generate: () => new OllamaGenerateStub(registry),
  embed: () => new OllamaEmbedStub(registry),
});
