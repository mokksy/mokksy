import { AssertionError } from "node:assert";
import { RecordedRequest, type JsonValue, type WireJournalEntry } from "./journal.ts";

/** How long, in milliseconds, a waiting check without an explicit timeout waits. */
export const DEFAULT_AWAIT = 5_000;

/** A journal entry of any type as `/__mokksy/events/query` sends it. */
export type WireEvent = WireJournalEntry & {
  seq: number;
  exchange: number;
  type: string;
  stream?: string;
  status?: number;
  error?: string;
  code?: number;
  reason?: string;
  aborted?: boolean;
  event?: string;
  bodyDropped?: string;
};

function orNull<T>(value: T | undefined): T | null {
  return value ?? null;
}

/**
 * One entry of the server's journal. A typed query, such as {@link EventQuery.response}, returns the matching
 * subtype. A property that does not apply to an event is `null`; a type this client does not know is a plain `Event`.
 *
 * ```ts
 * const response = await mokksy.awaitEvent(EventQuery.response().path("/payments"));
 * response.status; // 201
 * ```
 */
export class Event {
  /** Position in the journal; grows in the order events are recorded. */
  readonly seq: number;
  /** The `seq` of the `request` or `webhook` that began the exchange; WebSocket events carry that of the handshake. */
  readonly exchange: number;
  /**
   * What happened: `request`, `response`, `chunk`, `open`, `received`, `sent`, `close`, `webhook` or `webhookReply`.
   *
   * A WebSocket `sent` is recorded once the write succeeds, so a client may get the message just before the
   * event is visible, and the `received` event of its answer may come first: await `sent`, do not query once.
   */
  readonly type: string;
  /** The method of the request that the event belongs to. */
  readonly method: string;
  /** The path of the request that the event belongs to, without the scope prefix. */
  readonly path: string;
  readonly scope: string | null;
  /** Id of the stub that served or sent it; `null` if none did. */
  readonly matchedStub: string | null;
  readonly timestampMs: number;
  /** Id of the WebSocket or streamed reply. */
  readonly stream: string | null;
  /** The request of a `request`, `webhook` or `webhookReply`. */
  readonly request: RecordedRequest | null = null;
  /** The status of a `response` or `webhookReply`. */
  readonly status: number | null;
  /** Why a webhook got no status. */
  readonly error: string | null;
  /** As {@link RecordedRequest.binary}. */
  readonly binary: boolean | null;
  /** The close code of a `close`. */
  readonly code: number | null;
  /** The close reason of a `close`. */
  readonly reason: string | null;
  /** On a `close`, whether the connection or stream ended without completing. */
  readonly aborted: boolean | null;
  /** The SSE event name of a `chunk`. */
  readonly eventName: string | null;
  /** Why a body was not kept: `notRecorded` or `tooLarge`. */
  readonly bodyDropped: string | null;
  protected readonly data: RecordedRequest;

  /** @internal Built by {@link MokksyClient} from the server's answer. */
  constructor(wire: WireEvent) {
    this.data = new RecordedRequest(wire);
    this.seq = wire.seq;
    this.exchange = wire.exchange;
    this.type = wire.type;
    this.method = wire.method;
    this.path = wire.path;
    this.scope = this.data.scope;
    this.matchedStub = this.data.matchedStub;
    this.timestampMs = wire.timestampMs;
    this.stream = orNull(wire.stream);
    this.status = orNull(wire.status);
    this.error = orNull(wire.error);
    this.binary = this.data.binary;
    this.code = orNull(wire.code);
    this.reason = orNull(wire.reason);
    this.aborted = orNull(wire.aborted);
    this.eventName = orNull(wire.event);
    this.bodyDropped = orNull(wire.bodyDropped);
  }

  /** The body of the request, message, reply or chunk, as {@link RecordedRequest.body}. */
  body(): JsonValue;
  body(_pointer: string): JsonValue | undefined;
  body(pointer?: string): JsonValue | undefined {
    return pointer === undefined ? this.data.body() : this.data.body(pointer);
  }

  /** As {@link RecordedRequest.bodyBytes}. */
  bodyBytes(): Uint8Array { return this.data.bodyBytes(); }

  toString(): string {
    const { method, path, query } = this.data;
    return `#${this.seq} ${this.type} ${method} ${path}${query ? `?${query}` : ""}`
      + (this.status === null ? "" : ` ${this.status}`)
      + ` exchange=#${this.exchange}` + (this.stream === null ? "" : ` stream=${this.stream}`);
  }
}

/** A `request` the server received, or a `webhook` it is about to send. */
export class RequestEvent extends Event {
  declare readonly request: RecordedRequest;

  /** @internal */
  constructor(wire: WireEvent) {
    super(wire);
    this.request = this.data;
  }
}

/**
 * A `response`: the reply handed to the HTTP library, which does not prove the client got it. Its body is kept only if
 * the stub or server records responses.
 */
export class ResponseEvent extends Event {
  declare readonly status: number;
}

/** A `webhookReply`: what a webhook got back, with `status` or `error`. */
export class WebhookReplyEvent extends Event {
  /** The webhook as it was sent. */
  declare readonly request: RecordedRequest;

  /** @internal */
  constructor(wire: WireEvent) {
    super(wire);
    this.request = this.data;
  }
}

/** A WebSocket message, `received` or `sent`, or a `chunk` of a streamed reply. */
export class MessageEvent extends Event {
  /** The headers and query of the WebSocket handshake; `null` for a `chunk`. */
  get handshake(): RecordedRequest | null { return this.type === "chunk" ? null : this.data; }
}

/** A WebSocket `open` or `close`, or the `close` of a streamed reply. */
export class ConnectionEvent extends Event {
  /** The headers and query of the WebSocket handshake; `null` for the end of a streamed reply. */
  get handshake(): RecordedRequest | null { return Object.keys(this.data.headers).length === 0 ? null : this.data; }
}

const EVENT_TYPES: Record<string, typeof Event> = {
  request: RequestEvent, webhook: RequestEvent, response: ResponseEvent, webhookReply: WebhookReplyEvent,
  received: MessageEvent, sent: MessageEvent, chunk: MessageEvent, open: ConnectionEvent, close: ConnectionEvent,
};

/** @internal */
export function toEvent(wire: WireEvent): Event {
  return new (Object.hasOwn(EVENT_TYPES, wire.type) ? EVENT_TYPES[wire.type] : Event)(wire);
}

type EventPredicate<E extends Event> = (_event: E) => boolean;

type Criteria = {
  type?: string;
  path?: string;
  stub?: string;
  stream?: string;
  exchange?: number;
  status?: number;
  afterSeq: number;
  match: readonly object[];
  conditions: readonly EventPredicate<Event>[];
};

/**
 * Which events of the journal to look at; every condition must hold. Queries are immutable.
 * `E` is the type of the events the query returns.
 *
 * ```ts
 * const paid = EventQuery.request("/payments").matchEquals("/status", "paid");
 * await mokksy.awaitEvent(paid);
 * ```
 */
export class EventQuery<E extends Event = Event> {
  readonly #criteria: Criteria;

  private constructor(criteria: Criteria) {
    this.#criteria = criteria;
  }

  static #of<E extends Event>(type?: string): EventQuery<E> {
    return new EventQuery<E>({ type, afterSeq: 0, match: [], conditions: [] });
  }

  /** Every event. */
  static any(): EventQuery { return EventQuery.#of(); }
  /** Requests on exactly this path, without the scope prefix. */
  static request(path: string): EventQuery<RequestEvent> { return EventQuery.#of<RequestEvent>("request").path(path); }
  /** Replies of the server. */
  static response(): EventQuery<ResponseEvent> { return EventQuery.#of("response"); }
  /** WebSocket messages from the client. */
  static messageReceived(): EventQuery<MessageEvent> { return EventQuery.#of("received"); }
  /** WebSocket messages from the server. */
  static messageSent(): EventQuery<MessageEvent> { return EventQuery.#of("sent"); }
  /** Frames of streamed replies; recorded only when the stub or server records responses. */
  static streamChunk(): EventQuery<MessageEvent> { return EventQuery.#of("chunk"); }
  /** Opened WebSockets. */
  static connectionOpened(): EventQuery<ConnectionEvent> { return EventQuery.#of("open"); }
  /** Closed WebSockets and ended streamed replies. */
  static connectionClosed(): EventQuery<ConnectionEvent> { return EventQuery.#of("close"); }
  /** Webhooks the server sends. */
  static webhook(): EventQuery<RequestEvent> { return EventQuery.#of("webhook"); }
  /** What webhooks got back. */
  static webhookReply(): EventQuery<WebhookReplyEvent> { return EventQuery.#of("webhookReply"); }

  /** Only events on exactly this path, without the scope prefix. */
  path(path: string): EventQuery<E> { return this.#with({ path }); }
  /** Only events served or sent by this stub. */
  stub(stub: { readonly id: string }): EventQuery<E> { return this.#with({ stub: stub.id }); }
  /** Only events of the WebSocket or streamed reply with this id. */
  stream(id: string): EventQuery<E> { return this.#with({ stream: id }); }
  /** Only events of the same exchange as this one, such as the response to a request. */
  exchange(event: Event): EventQuery<E> { return this.#with({ exchange: event.exchange }); }
  /** Only replies with this status; for `response` and `webhookReply`. */
  status(status: number): EventQuery<E> { return this.#with({ status }); }
  /** Only events recorded after this one. */
  after(event: Event): EventQuery<E> { return this.afterPosition(event.seq); }
  /** @internal */
  afterPosition(seq: number): EventQuery<E> { return this.#with({ afterSeq: seq }); }
  /** Requires the body value at `path`, a JSON pointer as on a stub, to equal `equals`. */
  matchEquals(path: string, equals: unknown): EventQuery<E> { return this.#match({ path, equals }); }
  /** Requires the (stringified) body value at `path` to contain `contains`. */
  matchContains(path: string, contains: string): EventQuery<E> { return this.#match({ path, contains }); }
  /** Requires the body number at `path` to be within 1e-6 of `near`. */
  matchNear(path: string, near: number): EventQuery<E> { return this.#match({ path, near }); }

  /**
   * Requires the event to pass `condition`, for what the matchers cannot express. It runs in the test process, so the
   * server sends every event that meets the other conditions.
   *
   * ```ts
   * EventQuery.request("/payments").where((event) => "idempotency-key" in event.request.headers);
   * ```
   */
  where(condition: EventPredicate<E>): EventQuery<E> {
    // The server filters by type before filter() applies these predicates.
    return this.#with({ conditions: [...this.#criteria.conditions, condition as EventPredicate<Event>] });
  }

  /** @internal */
  get afterSeq(): number { return this.#criteria.afterSeq; }

  /** @internal The request body of the query endpoint; `limit` 0 means no limit. */
  toWire(after: number, limit: number): object {
    const { type, path, stub, stream, exchange, status, match, conditions } = this.#criteria;
    return {
      afterSeq: after,
      // the server cannot apply a condition, so it must not cut the result short
      ...(limit > 0 && conditions.length === 0 && { limit }),
      ...(type !== undefined && { type }),
      ...(path !== undefined && { path }),
      ...(stub !== undefined && { stub }),
      ...(stream !== undefined && { stream }),
      ...(exchange !== undefined && { exchange }),
      ...(status !== undefined && { status }),
      ...(match.length > 0 && { match }),
    };
  }

  /** @internal */
  filter(events: Event[]): E[] {
    // The server filters by type, so these are all E.
    return (events as E[]).filter((event) => this.#criteria.conditions.every((condition) => condition(event)));
  }

  toString(): string {
    const { type, path, stub, stream, exchange, status, afterSeq, match, conditions } = this.#criteria;
    return (type ?? "any event")
      + (path === undefined ? "" : ` ${path}`)
      + (stream === undefined ? "" : ` on ${stream}`)
      + (exchange === undefined ? "" : ` of exchange #${exchange}`)
      + (status === undefined ? "" : ` with status ${status}`)
      + (stub === undefined ? "" : ` served by ${stub}`)
      + (afterSeq === 0 ? "" : ` after #${afterSeq}`)
      + (match.length === 0 ? "" : ` matching ${match.map((m) => JSON.stringify(m)).join(", ")}`)
      + (conditions.length === 0 ? "" : " with a custom condition");
  }

  #match(matcher: object): EventQuery<E> {
    // a copy, as it will be sent: the caller may change its value later
    return this.#with({ match: [...this.#criteria.match, JSON.parse(JSON.stringify(matcher)) as object] });
  }
  #with(change: Partial<Criteria>): EventQuery<E> { return new EventQuery<E>({ ...this.#criteria, ...change }); }
}

export function requireDuration(ms: number): void {
  if (!Number.isFinite(ms) || ms < 0) throw new RangeError("timeout must be a non-negative finite number");
}

/**
 * Runs one request of a wait, giving it what is left of the wait plus a second to get the last answer; a
 * server that does not answer in time fails the check.
 */
export async function within<T>(remaining: number, request: (signal: AbortSignal) => Promise<T>): Promise<T> {
  const signal = AbortSignal.timeout(Math.ceil(Math.min(Math.max(remaining + 1_000, 1), 2_147_483_647)));
  try {
    return await request(signal);
  } catch (cause) {
    if (signal.aborted) throw new AssertionError({ message: "The server did not answer in time", operator: "await" });
    throw cause;
  }
}

/** Pauses between two requests of a wait, never past its deadline. */
export function pause(deadline: number): Promise<void> {
  return new Promise((resolve) => setTimeout(resolve, Math.min(20, Math.max(0, deadline - performance.now()))));
}
