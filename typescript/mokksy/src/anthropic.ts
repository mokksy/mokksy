import type { ChatApi } from "./chat.ts";

/** Anthropic messages, served by [ChatStub]. */
export const anthropicMessagesApi: ChatApi = {
  kind: "anthropic.messages", finishKey: "stopReason", systemPath: "/system", maxTokensPath: "/max_tokens",
};
