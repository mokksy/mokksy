import type { ChatApi } from "./chat.ts";

/** Anthropic messages, served by {@link ChatStub}. */
export const anthropicMessagesApi: ChatApi = {
  kind: "anthropic.messages", finishKey: "finishReason", systemPath: "/system", maxTokensPath: "/max_tokens",
};
