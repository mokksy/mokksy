import { Stub, streamIs, type Fields, type StubRegistry } from "./stub.ts";

export type ChatApi = { kind: string; finishKey: string; systemPath: string; maxTokensPath: string };

/** A chat API shaped like OpenAI chat completions; {@link ChatApi} holds what differs per provider. */
export class ChatStub extends Stub {
  #api: ChatApi;
  #finish: Fields = {};
  #toolCalls: object[] = [];
  protected override errorPriority = 1;

  constructor(client: StubRegistry, path: string, api: ChatApi) {
    super(client, path);
    this.#api = api;
  }

  model(v: string) { return this.matchEquals("/model", v); }
  temperature(v: number) { return this.matchNear("/temperature", v); }
  topP(v: number) { return this.matchNear("/top_p", v); }
  maxTokens(v: number) { return this.matchEquals(this.#api.maxTokensPath, v); }
  userMessageContains(text: string) { return this.matchContains("/messages/[role=user]/content", text); }
  systemMessageContains(text: string) { return this.matchContains(this.#api.systemPath, text); }
  finishReason(v: string) { this.#finish = { [this.#api.finishKey]: v }; return this; }

  /** Adds a tool call to the reply; the finish reason follows unless `finishReason` is set. */
  toolCall(name: string, args: object) { this.#toolCalls.push({ name, arguments: args }); return this; }

  /** Buffered JSON; answers when `stream` is false or omitted. */
  replyText(text: string) { return this.#reply(this.#api.kind, { text }, false); }
  /** Replies with the tool calls and no text. For a stream, use `replyStream([])`. */
  replyToolCalls() { return this.#reply(this.#api.kind, {}, false); }
  /** SSE; answers only `stream: true`. */
  replyStream(chunks: string[]) { return this.#reply(`${this.#api.kind}.stream`, { chunks }, true); }

  #reply(kind: string, fields: Fields, stream: boolean) {
    return this.reply(kind, { ...fields, ...this.#options() }, "", [streamIs(stream, false)]);
  }

  #options(): Fields {
    return { ...this.#finish, ...(this.#toolCalls.length > 0 && { toolCalls: this.#toolCalls }) };
  }
}
