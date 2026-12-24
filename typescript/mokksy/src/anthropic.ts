import { ChatStub, type ChatWire } from "./chat.ts";

/** Anthropic messages, served by {@link ChatStub}. */
export const anthropicMessagesWire: ChatWire = {
  kind: "anthropic.messages", finishKey: "finishReason", systemPath: "/system", maxTokensPath: "/max_tokens",
};

/** Anthropic messages; unlike other {@link ChatStub}s it can match `top_k`. */
export class AnthropicMessagesStub extends ChatStub {
  topK(v: number) { return this.matchEquals("/top_k", v); }
  /** A tool result in the history contains `text`. */
  toolResultContains(text: string) { return this.matchContains("/messages/*/content/[type=tool_result]/content", text); }
}
