import { Match } from "./match.ts";
import {
  embeddingsArgs, requireInteger, retryAfterHeaders, toolCallsOf,
  type AtLeastOne, type FinishReason, type ProviderError, type ReplyOptions, type StreamOptions, type ToolCalls,
} from "./reply.ts";
import { Stub, streamIs, type RegisteredStub, type Route } from "./stub.ts";

/** A stub of a provider's endpoint; `replyError` sends that provider's error body. */
export abstract class ProviderStub<E extends ProviderError | Omit<ProviderError, "type"> = ProviderError> extends Stub {
  /** The prefix of the error kind, such as `openai`. */
  protected abstract readonly provider: string;

  replyError(status: number, error: E): Promise<RegisteredStub> { return this.fail(status, error); }

  /** Backs `replyError`; a subclass with several routes or a `stream` condition passes them on. */
  protected async fail(status: number, { retryAfterMs, ...error }: ProviderError, route?: Route, offset?: boolean) {
    return this.answerError(`${this.provider}.error`,
      { status, ...error, headers: retryAfterHeaders(retryAfterMs) }, route, offset);
  }
}

/** An endpoint whose request names a `model` and has an `input`. */
export abstract class ModelInputStub<E extends ProviderError | Omit<ProviderError, "type"> = ProviderError>
  extends ProviderStub<E> {
  model(v: string) { return this.only("/model", v); }
  inputContains(text: string) { return this.body("/input", Match.contains(text)); }
}

/** An embeddings endpoint of OpenAI's shape. */
export abstract class EmbedStub<E extends ProviderError | Omit<ProviderError, "type"> = ProviderError>
  extends ModelInputStub<E> {
  /** Replies with these vectors in order. */
  replyEmbeddings(...args: [first: number[], ...rest: number[][]] | [first: number[], ...rest: number[][], options: ReplyOptions]): Promise<RegisteredStub> {
    const [embeddings, options] = embeddingsArgs(args);
    return this.answer(`${this.provider}.${this.verb}`, { ...options, embeddings });
  }

  /** The reply kind after the provider. */
  protected abstract readonly verb: string;
}

/** The fields of a reply that only tool calls and text can fill. */
export type ChatContent = { text: string; toolCall: ToolCalls };
/** What every chat reply offers; see {@link ChatApi}. */
export type CommonReply = ReplyOptions & AtLeastOne<ChatContent>;
export type CommonTextOptions = ReplyOptions & { toolCall?: ToolCalls };
export type CommonStreamOptions = StreamOptions & { toolCall?: ToolCalls };

export type ChatOptions = ReplyOptions & { finishReason?: FinishReason; messageId?: string };
export type ChatReply = ChatOptions & AtLeastOne<ChatContent>;
export type ChatTextOptions = ChatOptions & { toolCall?: ToolCalls };
export type ChatStreamOptions = ChatTextOptions & StreamOptions;

/** The request fields of the sampling matchers. */
export type SamplingPaths = { temperature: string; topP: string; maxOutputTokens: string };
export type ChatPaths = SamplingPaths & { userMessage: string; systemMessage: string; toolResult: string };

/**
 * A text generation endpoint. A provider supplies its request pointers and reply kind; `W`, `T` and `S` are what its
 * `reply`, `replyText` and `replyStream` take.
 */
export abstract class GenerationStub<W extends object, T extends object, S extends object,
  E extends ProviderError | Omit<ProviderError, "type"> = ProviderError> extends ProviderStub<E> {
  /** The reply kind; its stream is `<kind>.stream`. */
  protected abstract readonly kind: string;
  protected abstract readonly paths: SamplingPaths;
  /** What the API does when the request has no `stream` flag. */
  protected readonly streamsByDefault: boolean = false;

  model(v: string) { return this.only("/model", v); }
  temperature(v: number) { return this.only(this.paths.temperature, Match.near(v)); }
  topP(v: number) { return this.only(this.paths.topP, Match.near(v)); }
  /** The output token limit, whatever the provider calls it, e.g. `max_completion_tokens` or `num_predict`. */
  maxOutputTokens(v: number) {
    requireInteger(v, "maxOutputTokens");
    return this.only(this.paths.maxOutputTokens, v);
  }

  /** A buffered reply; answers when the request does not ask for a stream. */
  reply(reply: W): Promise<RegisteredStub> { return this.generate(false, reply); }
  replyText(text: string, options?: T): Promise<RegisteredStub> { return this.generate(false, { text, ...options }); }
  /** A streamed reply, one event per chunk. */
  replyStream(chunks: readonly string[], options?: S): Promise<RegisteredStub> {
    return this.generate(true, { chunks, ...options });
  }
  /** Answers both the buffered and the streaming requests. */
  override replyError(status: number, error: E) { return this.fail(status, error, undefined, true); }

  protected generate(stream: boolean, reply: object): Promise<RegisteredStub> {
    const { toolCall, ...fields } = reply as { toolCall?: ToolCalls };
    return this.answer(stream ? `${this.kind}.stream` : this.kind, { ...fields, toolCalls: toolCallsOf(toolCall) },
      { match: [streamIs(stream, this.streamsByDefault)] });
  }
}

/**
 * What the chat builders of every provider offer, under the same names. Use it for provider-neutral test helpers:
 *
 * ```ts
 * const askForWeather = (chat: ChatApi) => chat.reply({ toolCall: { name: "get_weather" } });
 * await askForWeather(mokksy.openai.chat().model("gpt-6-luna"));
 * await askForWeather(mokksy.gemini.generateContent());
 * ```
 */
export interface ChatApi {
  maxOutputTokens(v: number): this;
  userMessageContains(text: string): this;
  systemMessageContains(text: string): this;
  /** A tool result in the history contains `text`. */
  toolResultContains(text: string): this;
  reply(reply: CommonReply): Promise<RegisteredStub>;
  replyText(text: string, options?: CommonTextOptions): Promise<RegisteredStub>;
  replyStream(chunks: readonly string[], options?: CommonStreamOptions): Promise<RegisteredStub>;
  replyError(status: number, error: Omit<ProviderError, "type">): Promise<RegisteredStub>;
}

/** A chat endpoint. */
export abstract class ChatStub<W extends object = ChatReply, T extends object = ChatTextOptions,
  S extends object = ChatStreamOptions, E extends ProviderError | Omit<ProviderError, "type"> = ProviderError>
  extends GenerationStub<W, T, S, E> {
  protected abstract override readonly paths: ChatPaths;

  userMessageContains(text: string) { return this.body(this.paths.userMessage, Match.contains(text)); }
  systemMessageContains(text: string) { return this.body(this.paths.systemMessage, Match.contains(text)); }
  /** A tool result in the history contains `text`. */
  toolResultContains(text: string) { return this.body(this.paths.toolResult, Match.contains(text)); }
}
