import { ChatStub, EmbedStub, ModelInputStub, type ChatApi, type CommonReply, type CommonStreamOptions, type CommonTextOptions } from "./chat.ts";
import { requireInteger, toList, type AtLeastOne, type OneOrMany, type ReplyOptions } from "./reply.ts";
import type { RegisteredStub, StubRegistry } from "./stub.ts";

/** OpenAI chat completions; unlike other {@link ChatStub}s it can match `seed`. */
export class OpenAIChatStub extends ChatStub implements ChatApi {
  protected readonly provider = "openai";
  protected readonly kind = "openai.chat";
  protected readonly paths = {
    temperature: "/temperature", topP: "/top_p", maxOutputTokens: "/max_completion_tokens",
    userMessage: "/messages/[role=user]/content", systemMessage: "/messages/[role=system]/content",
    toolResult: "/messages/[role=tool]/content",
  };

  constructor(registry: StubRegistry) { super(registry, "/v1/chat/completions"); }

  seed(v: number) {
    requireInteger(v, "seed");
    return this.only("/seed", v);
  }
}

/** OpenAI Responses API. */
export class ResponsesStub extends ChatStub<CommonReply, CommonTextOptions, CommonStreamOptions>
  implements ChatApi {
  protected readonly provider = "openai";
  protected readonly kind = "openai.responses";
  protected readonly paths = {
    temperature: "/temperature", topP: "/top_p", maxOutputTokens: "/max_output_tokens",
    userMessage: "/input", systemMessage: "/instructions", toolResult: "/input/[type=function_call_output]/output",
  };

  constructor(registry: StubRegistry) { super(registry, "/v1/responses"); }

  instructionsContains(text: string) { return this.systemMessageContains(text); }
  /** Any string under `input` matches: text, image URL, file id or name. Same as `userMessageContains`. */
  inputContains(text: string) { return this.userMessageContains(text); }
}

/** OpenAI embeddings: the vectors are `data[i].embedding`, base64-encoded if the request asks for it, else floats. */
export class EmbeddingsStub extends EmbedStub {
  protected readonly provider = "openai";
  protected readonly verb = "embeddings";

  constructor(registry: StubRegistry) { super(registry, "/v1/embeddings"); }
}

export type ModerationCategory = { name: string; score: number; inputTypes?: string[] };
export type ModerationReply = ReplyOptions & AtLeastOne<{ flagged: boolean; category: OneOrMany<ModerationCategory> }>;

/** OpenAI moderation: the categories given are reported; the rest are not. */
export class ModerationStub extends ModelInputStub {
  protected readonly provider = "openai";

  constructor(registry: StubRegistry) { super(registry, "/v1/moderations"); }

  reply({ category, flagged, ...options }: ModerationReply): Promise<RegisteredStub> {
    return this.answer("openai.moderation", { ...options, flagged: flagged || undefined, categories: toList(category) ?? [] });
  }
}

/** The OpenAI endpoints, `mokksy.openai`. */
export const openai = (registry: StubRegistry) => ({
  chat: () => new OpenAIChatStub(registry),
  responses: () => new ResponsesStub(registry),
  embeddings: () => new EmbeddingsStub(registry),
  moderations: () => new ModerationStub(registry),
});
