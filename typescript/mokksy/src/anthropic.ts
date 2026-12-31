import { ChatStub, type ChatApi } from "./chat.ts";
import type { StubRegistry } from "./stub.ts";

/** Anthropic messages; unlike other {@link ChatStub}s it can match `top_k`. */
export class AnthropicMessagesStub extends ChatStub implements ChatApi {
  protected readonly provider = "anthropic";
  protected readonly kind = "anthropic.messages";
  protected readonly paths = {
    temperature: "/temperature", topP: "/top_p", maxOutputTokens: "/max_tokens",
    userMessage: "/messages/[role=user]/content", systemMessage: "/system",
    toolResult: "/messages/*/content/[type=tool_result]/content",
  };

  constructor(registry: StubRegistry) { super(registry, "/v1/messages"); }

  topK(v: number) { return this.body("/top_k", v); }
}

/** The Anthropic endpoints, `mokksy.anthropic`. */
export const anthropic = (registry: StubRegistry) => ({
  messages: () => new AnthropicMessagesStub(registry),
});
