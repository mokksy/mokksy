import { AssertionError } from "node:assert";
import { DEFAULT_AWAIT, pause, requireDuration, within, type Event, type EventQuery } from "./events.ts";
import { describeMisses, type JsonValue, type RecordedRequest } from "./journal.ts";
import { matcher, type Match } from "./match.ts";
import { defined, finiteJson, requireCount, requireErrorStatus } from "./reply.ts";

/** What a registered stub needs from the client: the journal of its own requests, and removal. */
export interface StubAdmin {
  requests(stubId: string): Promise<RecordedRequest[]>;
  matchCount(stubId: string, signal?: AbortSignal): Promise<number>;
  /** Unmatched requests, or only those whose closest stub is `closestStubId`. */
  unmatchedRequests(closestStubId?: string): Promise<RecordedRequest[]>;
  /** {@link unmatchedRequests}, with a line on how many the journal dropped, if any. */
  unmatchedWithNote(closestStubId?: string, signal?: AbortSignal): Promise<{ entries: RecordedRequest[]; note: string }>;
  removeStub(id: string): Promise<boolean>;
}

/** What a live connection needs from the client. */
export interface LiveAdmin {
  streamCommand(id: string, command: object): Promise<void>;
  awaitEvent<E extends Event>(query: EventQuery<E>, timeout: number): Promise<E>;
}

/** What a stub needs from the client: registering itself in the server's JSON format. */
export interface StubRegistry {
  register(stub: object): Promise<RegisteredStub>;
  /** `stub` as a {@link LiveStub}, whose connections `connect` turns into handles. */
  live<C>(stub: RegisteredStub, connect: (admin: LiveAdmin, id: string) => C): LiveStub<C>;
}

/**
 * The builders of a scope that are neither extended nor answered, each with where it was created. Kept here, not on
 * the registry, to stay out of the public types.
 */
export const unfinished = new WeakMap<StubRegistry, Map<object, Error>>();

/** A stub registered on the server. Counts come from the journal, so they survive a `once` stub being consumed. */
export class RegisteredStub {
  readonly id: string;
  readonly name?: string;
  #admin: StubAdmin;

  /** Built by {@link Mokksy.register}. */
  constructor(admin: StubAdmin, id: string, name?: string) {
    this.#admin = admin;
    this.id = id;
    this.name = name;
  }

  /** How many requests this stub served. */
  matchCount(): Promise<number> { return this.#admin.matchCount(this.id); }
  /** The requests this stub served that the journal still holds. */
  requests(): Promise<RecordedRequest[]> { return this.#admin.requests(this.id); }
  /** Removes the stub; false if it was already gone. */
  remove(): Promise<boolean> { return this.#admin.removeStub(this.id); }

  /** Throws an `AssertionError` unless the stub served exactly `times` requests, listing the near misses. */
  verify(times: number): Promise<void> { return this.#check(times, false); }
  /** Throws as {@link verify} does unless the stub served `times` requests or more. */
  verifyAtLeast(times: number): Promise<void> { return this.#check(times, true); }
  /** `verify(0)`. */
  verifyNever(): Promise<void> { return this.verify(0); }

  async #check(times: number, atLeast: boolean): Promise<void> {
    requireTimes(times);
    const actual = await this.matchCount();
    if (atLeast ? actual < times : actual !== times) {
      throw this.#mismatch(actual, times, await this.#admin.unmatchedWithNote(this.id), atLeast);
    }
  }

  /**
   * Waits up to `timeout` milliseconds until this stub has served at least `times` requests; throws like
   * {@link verify} when the timeout passes.
   */
  async awaitRequests(times: number, timeout = DEFAULT_AWAIT): Promise<void> {
    requireTimes(times);
    requireDuration(timeout);
    const deadline = performance.now() + timeout;
    for (;;) {
      const sentAt = performance.now();
      const actual = await within(deadline - sentAt, (signal) => this.#admin.matchCount(this.id, signal));
      if (actual >= times) return;
      if (sentAt >= deadline) {
        // a server that stalls here must not hide the failed count
        const misses = await within(0, (signal) => this.#admin.unmatchedWithNote(this.id, signal)).catch(() => undefined);
        throw this.#mismatch(actual, times, misses, false);
      }
      await pause(deadline);
    }
  }

  #mismatch(actual: number, times: number, nearMisses: { entries: RecordedRequest[]; note: string } | undefined,
    atLeast: boolean): AssertionError {
    const misses = nearMisses && describeMisses(nearMisses.entries);
    const near = nearMisses === undefined ? "the unmatched requests could not be listed"
      : misses ? `Unmatched requests that came closest:\n${misses}` : "no unmatched request came close to this stub";
    const note = nearMisses?.note ?? "";
    const who = this.name ? `${this.id} (${this.name})` : this.id;
    return new AssertionError({
      message: `Stub ${who} served ${actual} request(s), expected ${atLeast ? "at least " : ""}${times}; ${near}${note}`,
      actual, expected: times, operator: "verify",
    });
  }
}

/**
 * A registered stub that holds its connections open, so the test can drive them.
 *
 * ```ts
 * const events = await mokksy.sse("/events").replyLive();
 * // ... the client connects
 * await (await events.awaitConnection(5_000)).send("hi");
 * ```
 */
export class LiveStub<C> extends RegisteredStub {
  #connect: (timeout: number) => Promise<C>;

  /** Built by `replyLive` and `webSocket(path).onOpen().reply`. */
  constructor(admin: StubAdmin, id: string, name: string | undefined, connect: (timeout: number) => Promise<C>) {
    super(admin, id, name);
    this.#connect = connect;
  }

  /**
   * Waits up to `timeout` milliseconds for a connection this stub opened and returns its handle. Each connection is
   * returned once, the oldest first, so a second call waits for the client to connect again.
   */
  awaitConnection(timeout: number): Promise<C> { return this.#connect(timeout); }
}

function requireTimes(times: number): void {
  if (!Number.isInteger(times) || times < 0) throw new TypeError(`times must be a non-negative integer, got ${times}`);
}

/** Matches the request's `stream` flag; `whenMissing` is the API's default, which an absent flag also satisfies. */
export const streamIs = (value: boolean, whenMissing: boolean) =>
  whenMissing === value ? { path: "/stream", equalsOrMissing: value } : { path: "/stream", equals: value };

/** What one reply adds to the request side of its stub. */
export type Route = {
  /** In place of the builder's path; a regular expression with `pathIsRegex`. */
  path?: string;
  pathIsRegex?: boolean;
  /** Conditions after those of the builder. */
  match?: readonly object[];
  /** Unless the builder sets one. */
  priority?: number;
};

/**
 * A stub under construction: what it matches and how it is served. A `reply*` method of a subclass registers it and
 * returns the {@link RegisteredStub}. Builders are immutable: every other method returns a changed copy, so one can be
 * reused.
 */
export class Stub {
  // not `#private`: `copy` carries only ordinary properties
  protected readonly registry: StubRegistry;
  protected readonly path: string;
  /** `null` to match any method. */
  private readonly httpMethod: string | null;
  private readonly matches: readonly object[] = [];
  /** The condition each single-valued matcher added, by pointer. */
  private readonly shortcuts: Readonly<Record<string, object>> = {};
  private readonly headers: Readonly<Record<string, string>> = {};
  private readonly queryParams: Readonly<Record<string, string>> = {};
  private readonly bodyTexts: readonly string[] = [];
  private readonly isOnce: boolean = false;
  private readonly priorityValue?: number;
  private readonly stubName?: string;
  private readonly recording?: boolean;

  constructor(registry: StubRegistry, path: string, method: string | null = "POST") {
    this.registry = registry;
    this.path = path;
    this.httpMethod = method;
    unfinished.get(registry)?.set(this, new Error());
  }

  /**
   * This builder with `changes`; the receiver stays as it is. A subclass keeps what its builder methods set in
   * ordinary properties, not `#private` ones, and replaces them here instead of mutating them. `prototype` turns the
   * copy into another kind of builder.
   */
  protected copy(changes: object, prototype: object = Object.getPrototypeOf(this)): this {
    const copy = Object.assign(Object.create(prototype), this, changes) as this;
    unfinished.get(this.registry)?.delete(this);
    unfinished.get(this.registry)?.set(copy, new Error());
    return copy;
  }

  /**
   * Requires the body value at `pointer`, a JSON pointer with `*`, `[key=value]` filters, `**` and `{a,b}`, to equal a
   * plain value or to meet a {@link Match}.
   */
  body(pointer: string, expected: JsonValue | Match): this {
    return this.copy({ matches: [...this.matches, matcher(pointer, expected)] });
  }
  /** As {@link body}, replacing what an earlier call for this pointer added; backs `model` and the like. */
  protected only(pointer: string, expected: JsonValue | Match): this {
    const condition = matcher(pointer, expected);
    const matches: object[] = [...this.matches];
    const at = matches.indexOf(this.shortcuts[pointer]);
    matches.splice(at < 0 ? matches.length : at, at < 0 ? 0 : 1, condition);
    return this.copy({ matches, shortcuts: { ...this.shortcuts, [pointer]: condition } });
  }
  /** Requires the raw request body to contain `text`. */
  bodyContains(text: string): this { return this.copy({ bodyTexts: [...this.bodyTexts, text] }); }
  /** Requires a request header with exactly this value; the name is case-insensitive. */
  header(name: string, value: string): this { return this.copy({ headers: { ...this.headers, [name]: value } }); }
  /** Requires a query parameter with exactly this value. */
  query(name: string, value: string): this { return this.copy({ queryParams: { ...this.queryParams, [name]: value } }); }
  /** Serve a single request, then remove the stub. */
  once(): this { return this.copy({ isOnce: true }); }
  /** Breaks ties between equally specific stubs; higher wins. An error reply has priority 1 unless set. */
  priority(priority: number): this { return this.copy({ priorityValue: priority }); }
  /** A label, unique among the stubs of its scope, used in failure messages. */
  named(name: string): this { return this.copy({ stubName: name }); }
  /**
   * Whether the journal keeps the bodies of replies to this stub, and records each frame of a streamed one;
   * overrides the server's `MOKKSY_JOURNAL_RESPONSES`.
   */
  recordResponse(record: boolean): this { return this.copy({ recording: record }); }

  /** Registers the stub with a reply of `kind`; every `reply*` method ends here. */
  protected async answer(kind: string, fields: object = {}, route: Route = {}): Promise<RegisteredStub> {
    const reply = defined({ kind, ...fields });
    for (const key of ["delayMs", "chunkDelayMs"]) {
      if (reply[key] !== undefined) requireCount(reply[key] as number, key);
      if (reply[key] === 0) delete reply[key];
    }
    const match = [...this.matches, ...(route.match ?? [])];
    const priority = this.priorityValue ?? route.priority ?? 0;
    if (!Number.isInteger(priority)) throw new RangeError(`priority must be an integer, got ${priority}`);
    const stub = {
      ...(this.httpMethod !== null && { method: this.httpMethod }),
      path: route.path ?? this.path,
      ...(route.pathIsRegex && { pathIsRegex: true }),
      ...(Object.keys(this.headers).length > 0 && { headers: this.headers }),
      ...(Object.keys(this.queryParams).length > 0 && { query: this.queryParams }),
      ...(this.bodyTexts.length > 0 && { bodyContains: this.bodyTexts }),
      ...(match.length > 0 && { match }),
      ...(this.isOnce && { once: true }),
      ...(priority !== 0 && { priority }),
      ...defined({ name: this.stubName, recordResponse: this.recording }),
      reply,
    };
    finiteJson(stub); // a rejected reply leaves the stub unfinished
    unfinished.get(this.registry)?.delete(this);
    return this.registry.register(stub);
  }

  /**
   * As {@link answer}, for `replyError`, whose `fields` have a `status` from 400 to 599: priority 1 wins against an
   * equally specific reply. Where the replies carry a `stream` condition, `offset` adds an always-true one, as
   * specificity is compared before priority.
   */
  protected async answerError(kind: string, fields: object, route: Route = {}, offset = false): Promise<RegisteredStub> {
    requireErrorStatus((fields as { status: number }).status);
    const match = [...(route.match ?? []), ...(offset ? [{ path: "method", equals: this.httpMethod }] : [])];
    return this.answer(kind, fields, { ...route, match, priority: 1 });
  }
}
