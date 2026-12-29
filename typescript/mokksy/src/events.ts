import { AssertionError } from "node:assert";
import { RecordedRequest, type WireJournalEntry } from "./journal.ts";

/** How long, in milliseconds, a waiting check without an explicit timeout waits. */
export const DEFAULT_AWAIT = 5_000;

/** One entry of the server's journal. */
export class Event {
  /** Position in the journal; grows in the order events are recorded. */
  readonly seq: number;
  /**
   * What happened; `request` for a received request.
   *
   * A WebSocket `sent` is recorded once the write succeeds, so a client may get the message just before the
   * event is visible, and the `received` event of its answer may come first: await `sent`, do not query once.
   */
  readonly type: string;
  /** The request of the event. */
  readonly request: RecordedRequest;
  /** As {@link RecordedRequest.binary}. */
  readonly binary: boolean | null;

  /** @internal Built by {@link MokksyClient} from the server's answer. */
  constructor(wire: WireJournalEntry & { seq: number; type: string }) {
    this.seq = wire.seq;
    this.type = wire.type;
    this.request = new RecordedRequest(wire);
    this.binary = this.request.binary;
  }

  toString(): string {
    const { method, path, query } = this.request;
    return `#${this.seq} ${this.type} ${method} ${path}${query ? `?${query}` : ""}`;
  }
}

type Criteria = {
  type?: "request" | "received";
  path?: string;
  stub?: string;
  stream?: string;
  afterSeq: number;
  match: readonly object[];
  conditions: readonly ((event: Event) => boolean)[];
};

/**
 * Which events of the journal to look at; every condition must hold. Queries are immutable.
 *
 * ```ts
 * const paid = EventQuery.request("/payments").matchEquals("/status", "paid");
 * await mokksy.awaitEvent(paid);
 * ```
 */
export class EventQuery {
  readonly #criteria: Criteria;

  private constructor(criteria: Criteria) {
    this.#criteria = criteria;
  }

  /** Every event. */
  static any(): EventQuery { return new EventQuery({ afterSeq: 0, match: [], conditions: [] }); }
  /** Requests on exactly this path, without the scope prefix. */
  static request(path: string): EventQuery {
    return new EventQuery({ type: "request", path, afterSeq: 0, match: [], conditions: [] });
  }

  /** @internal Messages received on the WebSocket `stream`, after the event `afterSeq`. */
  static received(stream: string, afterSeq: number): EventQuery {
    return new EventQuery({ type: "received", stream, afterSeq, match: [], conditions: [] });
  }

  /** Only events served by this stub. */
  stub(stub: { readonly id: string }): EventQuery { return this.#with({ stub: stub.id }); }
  /** Only events recorded after this one. */
  after(event: Event): EventQuery { return this.#with({ afterSeq: event.seq }); }
  /** Requires the body value at `path`, a JSON pointer as on a stub, to equal `equals`. */
  matchEquals(path: string, equals: unknown): EventQuery { return this.#match({ path, equals }); }
  /** Requires the (stringified) body value at `path` to contain `contains`. */
  matchContains(path: string, contains: string): EventQuery { return this.#match({ path, contains }); }
  /** Requires the body number at `path` to be within 1e-6 of `near`. */
  matchNear(path: string, near: number): EventQuery { return this.#match({ path, near }); }

  /**
   * Requires the event to pass `condition`, for what the matchers cannot express. It runs in the test process, so the
   * server sends every event that meets the other conditions.
   *
   * ```ts
   * EventQuery.request("/payments").where((event) => "idempotency-key" in event.request.headers);
   * ```
   */
  where(condition: (event: Event) => boolean): EventQuery {
    return this.#with({ conditions: [...this.#criteria.conditions, condition] });
  }

  /** @internal */
  get afterSeq(): number { return this.#criteria.afterSeq; }

  /** @internal The request body of the query endpoint; `limit` 0 means no limit. */
  toWire(after: number, limit: number): object {
    const { type, path, stub, stream, match, conditions } = this.#criteria;
    return {
      afterSeq: after,
      // the server cannot apply a condition, so it must not cut the result short
      ...(limit > 0 && conditions.length === 0 && { limit }),
      ...(type !== undefined && { type }),
      ...(path !== undefined && { path }),
      ...(stub !== undefined && { stub }),
      ...(stream !== undefined && { stream }),
      ...(match.length > 0 && { match }),
    };
  }

  /** @internal */
  filter(events: Event[]): Event[] {
    return events.filter((event) => this.#criteria.conditions.every((condition) => condition(event)));
  }

  toString(): string {
    const { path, stub, stream, afterSeq, match, conditions } = this.#criteria;
    return (stream !== undefined ? `message received on ${stream}` : path === undefined ? "any event" : `request ${path}`)
      + (stub === undefined ? "" : ` served by ${stub}`)
      + (afterSeq === 0 ? "" : ` after #${afterSeq}`)
      + (match.length === 0 ? "" : ` matching ${match.map((m) => JSON.stringify(m)).join(", ")}`)
      + (conditions.length === 0 ? "" : " with a custom condition");
  }

  #match(matcher: object): EventQuery {
    // a copy, as it will be sent: the caller may change its value later
    return this.#with({ match: [...this.#criteria.match, JSON.parse(JSON.stringify(matcher)) as object] });
  }
  #with(change: Partial<Criteria>): EventQuery { return new EventQuery({ ...this.#criteria, ...change }); }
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
