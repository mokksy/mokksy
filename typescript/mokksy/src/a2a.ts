import { Stub, type Fields } from "./stub.ts";

/** A2A 1.0.0 (https://a2a-protocol.org/latest/specification/): JSON-RPC by default; `bareEvents()` for HTTP+JSON streams. */
export class A2AStub extends Stub {
  #id: Fields = {};
  #bare = false;

  method(v: string) { return this.matchEquals("/method", v); }
  /** Pins the response `id`; by default the request id is echoed. */
  responseId(id: string | number) { this.#id = { id }; return this; }

  replyResult(result: unknown) { return this.reply("a2a.result", { result, ...this.#id }); }
  replyRpcError(code: number, message: string) { return this.reply("a2a.error", { code, message, ...this.#id }); }
  /** Streams one SSE event per element. */
  replyEvents(events: unknown[]) { return this.reply("a2a.stream", { events, ...(this.#bare && { bare: true }), ...this.#id }); }
  /** Streams the events, then a JSON-RPC error that ends the stream; not with `bareEvents()`. */
  replyEventsThenError(events: unknown[], code: number, message: string) {
    return this.reply("a2a.stream", { events, error: { code, message }, ...(this.#bare && { bare: true }), ...this.#id });
  }
  /** Sends stream events without the JSON-RPC envelope, as the HTTP+JSON binding does; affects `replyEvents` only. */
  bareEvents() { this.#bare = true; return this; }
}
