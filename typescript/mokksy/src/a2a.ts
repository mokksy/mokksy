import { Stub, type Fields } from "./stub.ts";

/** A2A 1.0.0 (https://a2a-protocol.org/latest/specification/): JSON-RPC replies and HTTP+JSON stream events. */
export class A2AStub extends Stub {
  private readonly idFields: Fields = {};

  method(v: string) { return this.matchEquals("/method", v); }
  /** Pins the response `id`; by default the request id is echoed. */
  responseId(id: string | number) { return this.copy({ idFields: { id } }); }

  replyResult(result: unknown) { return this.reply("a2a.result", { result, ...this.idFields }); }
  replyRpcError(code: number, message: string) { return this.reply("a2a.error", { code, message, ...this.idFields }); }
  /** Streams one JSON-RPC result per SSE event. */
  replyEvents(events: unknown[]) { return this.reply("a2a.stream", { events, ...this.idFields }); }
  /** Streams the events, then a JSON-RPC error that ends the stream. */
  replyEventsThenError(events: unknown[], code: number, message: string) {
    return this.reply("a2a.stream", { events, error: { code, message }, ...this.idFields });
  }
  /** Streams unwrapped events for the HTTP+JSON binding. */
  replyBareEvents(events: unknown[]) { return this.reply("a2a.stream", { events, bare: true }); }
}
