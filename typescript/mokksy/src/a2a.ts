import { PlainStub } from "./http.ts";
import type { ReplyOptions, StreamOptions } from "./reply.ts";

export type A2AOptions = ReplyOptions & {
  /** Pins the response `id`; by default the request id is echoed. */
  responseId?: string | number;
};
export type A2AStreamOptions = A2AOptions & StreamOptions;

const withId = ({ responseId, ...options }: A2AStreamOptions = {}) => ({ ...options, id: responseId });

/** A2A 1.0.0 (https://a2a-protocol.org/latest/specification/): JSON-RPC replies and HTTP+JSON stream events. */
export class A2AStub extends PlainStub {
  method(v: string) { return this.body("/method", v); }

  replyResult(result: unknown, options?: A2AOptions) { return this.answer("a2a.result", { ...withId(options), result }); }
  replyRpcError(code: number, message: string, options?: A2AOptions) {
    return this.answer("a2a.error", { ...withId(options), code, message });
  }
  /** Streams one JSON-RPC result per SSE event. */
  replyEvents(events: unknown[], options?: A2AStreamOptions) {
    return this.answer("a2a.stream", { ...withId(options), events });
  }
  /** Streams the events, then a JSON-RPC error that ends the stream. */
  replyEventsThenError(events: unknown[], code: number, message: string, options?: A2AStreamOptions) {
    return this.answer("a2a.stream", { ...withId(options), events, error: { code, message } });
  }
  /** Streams unwrapped events for the HTTP+JSON binding. */
  replyBareEvents(events: unknown[], options?: StreamOptions) {
    return this.answer("a2a.stream", { ...options, events, bare: true });
  }
}
