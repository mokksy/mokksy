import type { JsonObject, JsonValue } from "./journal.ts";

export type OneOrMany<T> = T | readonly T[];
/** One tool call or a non-empty list of them. */
export type ToolCalls = ToolCall | readonly [ToolCall, ...ToolCall[]];
/** Why the generation ended, in the provider's own words. */
export type FinishReason = "stop" | "length" | "tool_calls" | "content_filter" | "end_turn" | "max_tokens" | "stop_sequence"
  | "tool_use" | "STOP" | "MAX_TOKENS" | "SAFETY" | (string & {});
/** An object with at least one of the properties of `T`, so that an empty reply fails to type-check. */
export type AtLeastOne<T> = { [K in keyof T]-?: Required<Pick<T, K>> & Partial<Omit<T, K>> }[keyof T];

/** Options of every reply. */
export type ReplyOptions = { delayMs?: number };
/** Options of every streamed reply. */
export type StreamOptions = ReplyOptions & { chunkDelayMs?: number };

/** A tool call of a reply; missing `arguments` are `{}`, a missing `id` is decided by the server. */
export type ToolCall = { name: string; arguments?: JsonObject; id?: string };

/** An error reply of a provider: the server builds the provider's error body. */
export type ProviderError = ReplyOptions & { message: string; type?: string; retryAfterMs?: number };

/** An error reply of a plain HTTP stub: `message` is sent as text, `json` as the body. */
export type HttpError = ReplyOptions & { retryAfterMs?: number }
  & ({ message: string; json?: never } | { json: JsonValue; message?: never });

/** `value` without its `undefined` properties. */
export function defined(value: object): Record<string, unknown> {
  return Object.fromEntries(Object.entries(value).filter(([, v]) => v !== undefined));
}

export function toList<T>(value: OneOrMany<T> | undefined): readonly T[] | undefined {
  return value === undefined ? undefined : Array.isArray(value) ? value : [value as T];
}

export function toolCallsOf(toolCall: ToolCalls | undefined): object[] | undefined {
  return toList(toolCall)?.map(({ name, arguments: args = {}, id }) => defined({ name, arguments: args, id }));
}

/** The `retry-after` header, in whole seconds rounded up. */
export function retryAfterHeaders(retryAfterMs: number | undefined): Record<string, string> | undefined {
  if (retryAfterMs === undefined) return undefined;
  requireCount(retryAfterMs, "retryAfterMs");
  return { "retry-after": String(Math.ceil(retryAfterMs / 1000)) };
}

export function requireInteger(value: number, name: string): void {
  if (!Number.isInteger(value)) throw new RangeError(`${name} must be an integer, got ${value}`);
}

/** A whole number of milliseconds, tokens and the like. */
export function requireCount(value: number, name: string): void {
  if (!Number.isInteger(value) || value < 0) throw new RangeError(`${name} must be a non-negative integer, got ${value}`);
}

/** `JSON.stringify`, except that it rejects the numbers JSON has no form for instead of sending `null`. */
export function finiteJson(value: unknown): string | undefined {
  return JSON.stringify(value, (_key, v) => {
    if (typeof v === "number" && !Number.isFinite(v)) throw new RangeError(`JSON has no ${v}`);
    return v;
  });
}

export function requireErrorStatus(status: number): void {
  if (!Number.isInteger(status) || status < 400 || status > 599) {
    throw new RangeError(`an error status is from 400 to 599, got ${status}`);
  }
}

/** Splits the trailing options off the vectors of `replyEmbeddings(...vectors, options?)`. */
export function embeddingsArgs(args: readonly (number[] | ReplyOptions)[]): [number[][], ReplyOptions] {
  const last = args.at(-1);
  return last === undefined || Array.isArray(last)
    ? [args as number[][], {}]
    : [args.slice(0, -1) as number[][], last];
}
