import { Stub, type Fields, type StubRegistry } from "./stub.ts";

export type ChatApi = { kind: string; finishKey: string; systemPath: string; maxTokensPath: string };

/** OpenAI chat completions or Anthropic messages. */
export class ChatStub extends Stub {
  #api: ChatApi;
  #finish: Fields = {};
  #toolCalls: object[] = [];

  constructor(client: StubRegistry, path: string, api: ChatApi) {
    super(client, path);
    this.#api = api;
  }

  model(v: string) { return this.matchEquals("/model", v); }
  temperature(v: number) { return this.matchEquals("/temperature", v); }
  seed(v: number) { return this.matchEquals("/seed", v); }
  topP(v: number) { return this.matchEquals("/top_p", v); }
  maxTokens(v: number) { return this.matchEquals(this.#api.maxTokensPath, v); }
  userMessageContains(text: string) { return this.matchContains("/messages/[role=user]/content", text); }
  systemMessageContains(text: string) { return this.matchContains(this.#api.systemPath, text); }
  finishReason(v: string) { this.#finish = { [this.#api.finishKey]: v }; return this; }

  /** Adds a tool call to the reply; the finish reason follows unless `finishReason` is set. */
  toolCall(name: string, args: object) { this.#toolCalls.push({ name, arguments: args }); return this; }

  replyText(text: string) { return this.reply(this.#api.kind, { text, ...this.#options() }); }
  /** Replies with the tool calls and no text. For a stream, use `replyStream([])`. */
  replyToolCalls() { return this.reply(this.#api.kind, this.#options()); }
  replyStream(chunks: string[]) { return this.reply(`${this.#api.kind}.stream`, { chunks, ...this.#options() }); }

  #options(): Fields {
    return { ...this.#finish, ...(this.#toolCalls.length > 0 && { toolCalls: this.#toolCalls }) };
  }
}

export const openaiChatApi: ChatApi = {
  kind: "openai.chat", finishKey: "finishReason",
  systemPath: "/messages/[role=system]/content", maxTokensPath: "/max_completion_tokens",
};

export const anthropicMessagesApi: ChatApi = {
  kind: "anthropic.messages", finishKey: "stopReason", systemPath: "/system", maxTokensPath: "/max_tokens",
};
