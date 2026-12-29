import { AssertionError } from "node:assert";
import { DEFAULT_AWAIT, pause, requireDuration, within } from "./events.ts";
import { describeMisses, type JsonObject, type RecordedRequest } from "./journal.ts";

export type Fields = Record<string, unknown>;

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

/** The one thing a stub needs from the client: registering itself in the server's JSON format. */
export interface StubRegistry {
  register(stub: object): Promise<RegisteredStub>;
}

/** A stub registered on the server. Counts come from the journal, so they survive a `once` stub being consumed. */
export class RegisteredStub {
  readonly id: string;
  readonly name?: string;
  #admin: StubAdmin;

  /** @internal Built by {@link MokksyClient.register}. */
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
  async verify({ times }: { times: number }): Promise<void> {
    requireTimes(times);
    const actual = await this.matchCount();
    if (actual !== times) throw this.#mismatch(actual, times, await this.#admin.unmatchedWithNote(this.id));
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
        throw this.#mismatch(actual, times, misses);
      }
      await pause(deadline);
    }
  }

  #mismatch(actual: number, times: number, nearMisses?: { entries: RecordedRequest[]; note: string }): AssertionError {
    const misses = nearMisses && describeMisses(nearMisses.entries);
    const near = nearMisses === undefined ? "the unmatched requests could not be listed"
      : misses ? `Unmatched requests that came closest:\n${misses}` : "no unmatched request came close to this stub";
    const note = nearMisses?.note ?? "";
    const who = this.name ? `${this.id} (${this.name})` : this.id;
    return new AssertionError({
      message: `Stub ${who} served ${actual} request(s), expected ${times}; ${near}${note}`,
      actual, expected: times, operator: "verify",
    });
  }
}

function requireTimes(times: number): void {
  if (!Number.isInteger(times) || times < 0) throw new TypeError(`times must be a non-negative integer, got ${times}`);
}

/** Matches the request's `stream` flag; `whenMissing` is the API's default, which an absent flag also satisfies. */
export const streamIs = (value: boolean, whenMissing: boolean) =>
  whenMissing === value ? { path: "/stream", equalsOrMissing: value } : { path: "/stream", equals: value };

/** A stub under construction, `POST` unless its builder says otherwise; a `reply*` method registers it and returns the {@link RegisteredStub}. */
export class Stub {
  #client: StubRegistry;
  #path: string;
  #method: string;
  #match: object[] = [];
  #headers = new Map<string, string>();
  #once = false;
  #recordResponse?: boolean;
  #delayMs = 0;
  #chunkDelayMs = 0;
  #toolCalls: object[] = [];

  constructor(client: StubRegistry, path: string, method = "POST") {
    this.#client = client;
    this.#path = path;
    this.#method = method;
  }

  /** `path` is a JSON pointer into the request body, with `*` and `[key=value]` filters, `**` and `{a,b}`. */
  matchEquals(path: string, equals: unknown): this { this.#match.push({ path, equals }); return this; }
  matchContains(path: string, contains: string): this { this.#match.push({ path, contains }); return this; }
  /** Matches a number within `epsilon` (default `1e-6`) of `near`, tolerating float rounding such as `0.7` sent as an f32. */
  matchNear(path: string, near: number, epsilon?: number): this {
    this.#match.push({ path, near, ...(epsilon !== undefined && epsilon !== 1e-6 && { epsilon }) });
    return this;
  }
  /** Requires a request header with exactly this value; the name is case-insensitive. */
  header(name: string, value: string): this { this.#headers.set(name, value); return this; }
  delay(ms: number): this { if (!Number.isFinite(ms)) throw new RangeError("delay must be finite"); this.#delayMs = ms; return this; }
  delayBetweenChunks(ms: number): this { if (!Number.isFinite(ms)) throw new RangeError("delay must be finite"); this.#chunkDelayMs = ms; return this; }
  /** Serve a single request, then remove the stub. */
  once(): this { this.#once = true; return this; }
  /**
   * Whether the journal keeps the bodies of replies to this stub, and records each frame of a streamed one;
   * overrides the server's `MOKKSY_JOURNAL_RESPONSES`.
   */
  recordResponse(record: boolean): this { this.#recordResponse = record; return this; }

  /** Backs `toolCall` of the chat builders. */
  protected addToolCall(name: string, args: JsonObject, id?: string): this {
    this.#toolCalls.push({ name, arguments: args, ...(id !== undefined && { id }) });
    return this;
  }
  protected toolCallFields(): Fields { return this.#toolCalls.length > 0 ? { toolCalls: this.#toolCalls } : {}; }
  protected requireToolCalls(): void {
    if (this.#toolCalls.length === 0) throw new Error("call toolCall(...) before replyToolCalls()");
  }

  /** Stream-aware builders raise this: their replies carry a `stream` condition, which would otherwise outrank an error. */
  protected errorPriority = 0;

  replyError(status: number, body: string, contentType = "application/json"): Promise<RegisteredStub> {
    // Specificity is compared before priority: an always-true condition offsets the `stream` condition of the replies.
    const offsetsStream = this.errorPriority > 0 ? [{ path: "method", equals: this.#method }] : [];
    return this.reply("raw", {
      ...(status !== 200 && { status }), body, ...(contentType !== "application/json" && { contentType }),
    }, "", offsetsStream, this.errorPriority);
  }

  protected reply(kind: string, fields: Fields, pathSuffix = "", extraMatch: object[] = [], priority = 0): Promise<RegisteredStub> {
    const headers = Object.fromEntries(this.#headers);
    return this.#client.register({
      method: this.#method,
      // A suffix that is a group, such as `:(a|b)`, is a regular expression; the path before it is matched literally.
      ...(pathSuffix.startsWith(":(")
        ? { path: this.#path.replace(/[.*+?^${}()|[\]\\]/g, "\\$&") + pathSuffix, pathIsRegex: true }
        : { path: this.#path + pathSuffix }),
      ...(Object.keys(headers).length > 0 && { headers }),
      ...(this.#match.length + extraMatch.length > 0 && { match: [...this.#match, ...extraMatch] }),
      ...(this.#once && { once: true }), ...(this.#recordResponse !== undefined && { recordResponse: this.#recordResponse }), ...(priority !== 0 && { priority }),
      respond: {
        kind,
        ...(this.#delayMs !== 0 && { delayMs: this.#delayMs }),
        ...(this.#chunkDelayMs !== 0 && { chunkDelayMs: this.#chunkDelayMs }),
        ...fields,
      },
    });
  }
}
