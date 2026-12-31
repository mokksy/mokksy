import type { JsonObject } from "./journal.ts";
import { Stub, streamIs, type Fields, type RegisteredStub, type StubRegistry } from "./stub.ts";

/**
 * What the chat builders of every provider offer, under the same names. Use it for provider-neutral test helpers:
 *
 * ```ts
 * const askForWeather = (chat: ChatApi) => chat.toolCall("get_weather", { city: "Tallinn" }).replyToolCalls();
 * await askForWeather(mokksy.openaiChat().model("gpt-6-luna"));
 * await askForWeather(mokksy.gemini("gemini-2.0-flash"));
 * ```
 */
export interface ChatApi {
  /** The output token limit, whatever the provider calls it, e.g. `max_completion_tokens` or `num_predict`. */
  maxOutputTokens(v: number): this;
  userMessageContains(text: string): this;
  systemMessageContains(text: string): this;
  /** A tool result in the history contains `text`. */
  toolResultContains(text: string): this;
  /** Adds a tool call to the reply. */
  toolCall(name: string, args?: JsonObject, id?: string): this;
  delayBetweenChunks(ms: number): this;
  replyText(text: string): Promise<RegisteredStub>;
  replyStream(chunks: readonly string[]): Promise<RegisteredStub>;
  /** Replies with the tool calls and no text; rejects if there are none. For a stream, use `replyStream([])`. */
  replyToolCalls(): Promise<RegisteredStub>;
}

export type ChatWire = { kind: string; finishKey: string; systemPath: string; maxTokensPath: string };

/** A chat API shaped like OpenAI chat completions; {@link ChatWire} holds what differs per provider. */
export abstract class ChatStub extends Stub implements ChatApi {
  private readonly wire: ChatWire;
  private readonly finish: Fields = {};
  protected override errorPriority = 1;

  constructor(client: StubRegistry, path: string, wire: ChatWire) {
    super(client, path);
    this.wire = wire;
  }

  model(v: string) { return this.matchEquals("/model", v); }
  temperature(v: number) { return this.matchNear("/temperature", v); }
  topP(v: number) { return this.matchNear("/top_p", v); }
  maxOutputTokens(v: number) { return this.matchEquals(this.wire.maxTokensPath, v); }
  userMessageContains(text: string) { return this.matchContains("/messages/[role=user]/content", text); }
  systemMessageContains(text: string) { return this.matchContains(this.wire.systemPath, text); }
  abstract toolResultContains(text: string): this;
  finishReason(v: string) { return this.copy({ finish: { [this.wire.finishKey]: v } }); }

  /** Adds a tool call to the reply; the finish reason follows unless `finishReason` is set. */
  toolCall(name: string, args: JsonObject = {}, id?: string) { return this.addToolCall(name, args, id); }

  /** Buffered JSON; answers when `stream` is false or omitted. */
  replyText(text: string) { return this.replyAs(this.wire.kind, { text }, false); }
  async replyToolCalls() { this.requireToolCalls(); return this.replyAs(this.wire.kind, {}, false); }
  /** SSE; answers only `stream: true`. */
  replyStream(chunks: readonly string[]) { return this.replyAs(`${this.wire.kind}.stream`, { chunks }, true); }

  private replyAs(kind: string, fields: Fields, stream: boolean) {
    return this.reply(kind, { ...fields, ...this.options() }, "", [streamIs(stream, false)]);
  }

  private options(): Fields {
    return { ...this.finish, ...this.toolCallFields() };
  }
}
