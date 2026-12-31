import { RegisteredStub, unfinished, type StubAdmin } from "./stub.ts";
import { AssertionError } from "node:assert";
import { describeMisses, RecordedRequest, type WireJournalEntry } from "./journal.ts";
import { DEFAULT_AWAIT, EventQuery, pause, requireDuration, toEvent, within, type Event, type WireEvent } from "./events.ts";
import { A2AStub } from "./a2a.ts";
import { anthropic } from "./anthropic.ts";
import { Gemini } from "./gemini.ts";
import { HttpStub } from "./http.ts";
import { McpStub } from "./mcp.ts";
import { ollama } from "./ollama.ts";
import { openai } from "./openai.ts";
import { MokksyServer } from "./server.ts";
import { LiveStream, StreamStub } from "./streams.ts";
import { defined, finiteJson, requireCount, type ReplyOptions } from "./reply.ts";
import { WebSocketConnection, WebSocketStub } from "./websockets.ts";
import type { JsonValue } from "./journal.ts";

/** `Mokksy` or a subclass with the same constructor; its factories return instances of the class they are called on. */
export interface ClientClass<T extends Mokksy> {
  new (baseUrl: string, scope?: string): T;
  defaultBinary(): string | undefined;
}

/**
 * A view of a server with stubs and a request journal of its own, from `scope()`; a `Mokksy` can be used wherever one
 * is expected.
 */
export type MokksyScope = Omit<Mokksy, "scope">;

/**
 * Registers stubs and reads the request journal of a running `mokksy`. A subclass may add builders for the kinds of
 * its own server; it must keep this constructor.
 */
export class Mokksy implements StubAdmin {
  /** Where to point the SDK under test. */
  readonly baseUrl: string;
  #root: string;
  #scope: string | undefined;
  #ownedServer: MokksyServer | undefined;
  #closed = false;
  /** The WebSocket connections `awaitWebSocket` has returned. */
  #handedOut = new Set<string>();

  constructor(baseUrl: string, scope?: string) {
    let end = baseUrl.length;
    while (end > 0 && baseUrl[end - 1] === "/") end--; // linear, unlike /\/+$/ (CodeQL js/polynomial-redos)
    this.#root = baseUrl.slice(0, end);
    this.#scope = scope;
    if (scope) unfinished.set(this, new Map());
    this.baseUrl = scope ? `${this.#root}/__scope/${scope}` : this.#root;
  }

  /**
   * A private view of the same server: its stubs answer only requests sent to its `baseUrl`, and its request
   * log, verifications and `reset` cover only those. `close` it when done: it fails if a stub builder of this scope
   * was neither extended nor answered.
   */
  scope(): Omit<this, "scope"> {
    const scope = crypto.randomUUID();
    const client = new (this.constructor as new (baseUrl: string, scope: string) => this)(this.#root, scope);
    if (client.#root !== this.#root || client.#scope !== scope || client.baseUrl !== `${this.#root}/__scope/${scope}`) {
      throw new Error("Client constructor must forward the scope argument");
    }
    return client;
  }

  /** The binary `open` and `shared` start when neither an explicit binary nor `MOKKSY_BIN` is set. */
  static defaultBinary(): string | undefined { return undefined; }

  /** Like the constructor, but fails right away if nothing is listening. */
  static connect<T extends Mokksy>(this: ClientClass<T>, baseUrl: string): Promise<T> {
    return Mokksy.#connect(this, baseUrl);
  }

  static async #connect<T extends Mokksy>(type: ClientClass<T>, baseUrl: string): Promise<T> {
    const client = new type(baseUrl);
    const health = await fetch(`${client.baseUrl}/__mokksy/health`, { signal: AbortSignal.timeout(5000) })
      .catch((cause) => {
        throw new Error(`Cannot reach mokksy at ${baseUrl}`, { cause });
      });
    if (!health.ok) throw new Error(`Cannot reach mokksy at ${baseUrl}: health check returned ${health.status}`);
    return client;
  }

  /** Starts a local server: the `binary` given, `MOKKSY_BIN`, `defaultBinary()`, the bundled one or `mokksy` on `PATH`. */
  static start<T extends Mokksy>(this: ClientClass<T>, options: { binary?: string } = {}): Promise<T> {
    return Mokksy.#start(this, options.binary);
  }

  static async #start<T extends Mokksy>(type: ClientClass<T>, binary?: string): Promise<T> {
    const server = await MokksyServer.start(binary ?? process.env.MOKKSY_BIN ?? type.defaultBinary());
    try {
      const client = new type(server.baseUrl);
      client.#ownedServer = server;
      return client;
    } catch (error) {
      await server.close();
      throw error;
    }
  }

  /** Connects to the configured URL, or starts a local server. Explicit settings override the environment. */
  static open<T extends Mokksy>(this: ClientClass<T>, options: { url?: string; binary?: string } = {}): Promise<T> {
    return Mokksy.#open(this, options);
  }

  static async #open<T extends Mokksy>(type: ClientClass<T>, options: { url?: string; binary?: string }): Promise<T> {
    // [CLIENT-12]
    const url = options.url ?? process.env.MOKKSY_URL;
    return url !== undefined ? Mokksy.#connect(type, url) : Mokksy.#start(type, options.binary);
  }

  static #shared = new Map<ClientClass<Mokksy>, Promise<Mokksy>>();
  static #sharedOwners = new Map<ClientClass<Mokksy>, Mokksy>();
  static #exitHook = false;

  /**
   * The one server of this process and class, started by `open` on first use and shared by every caller. It stops on
   * `stopShared()` or when the process exits. The returned client's `close()` leaves the server running.
   */
  static async shared<T extends Mokksy>(this: ClientClass<T>, options: { url?: string; binary?: string } = {}): Promise<T> {
    let shared = Mokksy.#shared.get(this);
    if (shared === undefined) {
      // Reserve the shared startup before invoking subclass code.
      const starting: Promise<Mokksy> = Promise.resolve().then(() => Mokksy.#open(this, options)).then(
        (owner) => {
          owner.#ownedServer?.unref();
          return owner;
        },
        (error) => {
          if (Mokksy.#shared.get(this) === starting) Mokksy.#shared.delete(this);
          throw error;
        },
      );
      shared = starting;
      Mokksy.#shared.set(this, starting);
      if (!Mokksy.#exitHook) {
        Mokksy.#exitHook = true;
        // sync: only a kill can run in an exit handler
        process.once("exit", () => Mokksy.#sharedOwners.forEach((owner) => void owner.#closeOwnedServer()));
      }
      starting.then(
        (owner) => {
          if (Mokksy.#shared.get(this) === starting) Mokksy.#sharedOwners.set(this, owner);
        },
        () => undefined,
      );
    }
    return new this((await shared).#root);
  }

  /** Stops the server of this class's `shared()`, if it was started; the next `shared()` starts a new one. */
  static async stopShared(): Promise<void> {
    const type = typeof this === "function" ? this : Mokksy;
    const owner = Mokksy.#shared.get(type);
    Mokksy.#shared.delete(type);
    Mokksy.#sharedOwners.delete(type);
    const client = await owner?.catch(() => undefined);
    await (client && client.#closeOwnedServer());
  }

  /**
   * On a scope, removes its stubs and requests. On a client returned by `open`, stops the server it started and
   * resolves once that process has exited, killing it forcibly after 5 s. Does nothing on a connected or shared client. `await using` calls it.
   * Closing again does nothing, so stubs registered through an already closed scope are not removed; use `reset`.
   * A scope with an unfinished stub builder is reset first, then this rejects, naming where the builder was created.
   */
  async close(): Promise<void> {
    if (this.#closed) return;
    if (this.#scope) await this.reset();
    else await this.#closeOwnedServer();
    this.#closed = true;
    const open = unfinished.get(this);
    if (open?.size) {
      const lines = [...open.values()].map((created) => `\n  ${callSite(created)}`);
      throw new Error(`Unfinished stub: a builder was neither extended nor answered, created${lines.join("")}`);
    }
  }

  // kills before its first await, as the process exit hook needs
  #closeOwnedServer(): Promise<void> | undefined {
    return this.#ownedServer?.close();
  }

  [Symbol.asyncDispose](): Promise<void> {
    return this.close();
  }

  /** OpenAI stubs: `openai.chat()`, `responses()`, `embeddings()` and `moderations()`. */
  get openai() { return openai(this); }
  /** Anthropic stubs: `anthropic.messages()`. */
  get anthropic() { return anthropic(this); }
  /** Ollama stubs: `ollama.chat()`, `generate()` and `embed()`. */
  get ollama() { return ollama(this); }
  /** Gemini stubs: `gemini.generateContent()`, `embedContent()`, `countTokens()` and `vertex(project, location)`. */
  get gemini(): Gemini { return new Gemini(this); }

  /** HTTP stubs: the verb and the exact path, without the query string. */
  get(path: string): HttpStub { return new HttpStub(this, path, "GET"); }
  post(path: string): HttpStub { return new HttpStub(this, path, "POST"); }
  put(path: string): HttpStub { return new HttpStub(this, path, "PUT"); }
  patch(path: string): HttpStub { return new HttpStub(this, path, "PATCH"); }
  delete(path: string): HttpStub { return new HttpStub(this, path, "DELETE"); }
  head(path: string): HttpStub { return new HttpStub(this, path, "HEAD"); }
  options(path: string): HttpStub { return new HttpStub(this, path, "OPTIONS"); }

  /** MCP stubs (stateless JSON-RPC; the request `id` is echoed). */
  mcp(path = "/mcp"): McpStub {
    return new McpStub(this, path);
  }

  /** A streaming stub for any POST endpoint. */
  stream(path: string): StreamStub { return new StreamStub(this, path); }

  /**
   * A WebSocket endpoint: `webSocket(path).onOpen().reply(script)` and `webSocket(path).onMessage().reply(script)`.
   *
   * @experimental
   */
  webSocket(path: string): WebSocketStub { return new WebSocketStub(this, path); }

  /** Waits up to `timeout` milliseconds for a client to open a live stream on `path`. */
  async awaitLiveStream(path: string, timeout: number): Promise<LiveStream> {
    const id = await this.#awaitStream(path, timeout, false, "live stream");
    return new LiveStream({
      sendStreamCommand: (id, action, data, event) => this.#streamCommand(id, {
        action, ...(data !== undefined && { data }), ...(event !== undefined && { event }),
      }),
    }, id);
  }

  /**
   * Waits up to `timeout` milliseconds until a WebSocket is open on `path`; returns the connection, to send to it and
   * await its messages. This client returns each connection once, the oldest open one first. A client of the whole
   * server also gets the connections of every `scope()`.
   * Only connections still open are seen, not one that has already closed.
   *
   * ```ts
   * const connection = await mokksy.awaitWebSocket("/realtime", 5_000);
   * ```
   */
  async awaitWebSocket(path: string, timeout: number): Promise<WebSocketConnection> {
    const id = await this.#awaitStream(path, timeout, true, "WebSocket");
    return new WebSocketConnection({
      streamCommand: (id, command) => this.#streamCommand(id, command),
      awaitEvent: (query, timeout) => this.awaitEvent(query, timeout),
    }, id);
  }

  async #awaitStream(path: string, timeout: number, webSocket: boolean, what: string): Promise<string> {
    if (!Number.isFinite(timeout) || timeout < 0) throw new RangeError("timeout must be a non-negative finite number");
    const deadline = performance.now() + timeout;
    while (performance.now() < deadline) {
      const remaining = deadline - performance.now();
      let streams: { id: string; kind?: string }[];
      try {
        const r = await this.#send("GET", `/__mokksy/streams?path=${encodeURIComponent(path)}`, undefined,
          AbortSignal.timeout(Math.max(1, Math.ceil(Math.min(remaining, 2_147_483_647)))));
        if (!r.ok) throw new Error(`Cannot list streams: ${r.status} ${await r.text()}`);
        streams = await r.json() as { id: string; kind?: string }[];
        if (performance.now() >= deadline) break;
      } catch (cause) {
        if (cause instanceof DOMException && cause.name === "TimeoutError") {
          if (performance.now() < deadline) continue;
          break;
        }
        throw cause;
      }
      // only a WebSocket is listed with a kind
      const open = streams.find((stream) =>
        (stream.kind !== undefined) === webSocket && !(webSocket && this.#handedOut.has(stream.id)));
      if (open !== undefined) {
        if (webSocket) this.#handedOut.add(open.id);
        return open.id;
      }
      await new Promise((resolve) => setTimeout(resolve, Math.min(20, Math.max(0, deadline - performance.now()))));
    }
    throw new Error(`No ${what} opened on ${path} within ${timeout}ms`);
  }

  async #streamCommand(id: string, command: object): Promise<void> {
    const r = await this.#send("POST", `/__mokksy/streams/${encodeURIComponent(id)}/commands`, command);
    if (r.status !== 204) throw new Error(`Stream command rejected: ${r.status} ${await r.text()}`);
  }

  /** A2A JSON-RPC stubs on `POST <path>`; give each test its own path to share one server. */
  a2a(path = "/"): A2AStub {
    return new A2AStub(this, path);
  }

  /** Serves the agent card at `<prefix>/.well-known/agent-card.json`. */
  async agentCard(card: object, prefix = "", { delayMs = 0 }: ReplyOptions = {}): Promise<RegisteredStub> {
    // what goes on the wire decides: a Date or a `toJSON` is not an object there, and a Map would be an empty one
    const body = finiteJson(card);
    if (card instanceof Map || !body?.startsWith("{")) throw new TypeError("agentCard takes a native object, not JSON text");
    requireCount(delayMs, "delayMs");
    return this.register({
      method: "GET", path: `${prefix}/.well-known/agent-card.json`,
      reply: defined({ kind: "raw", delayMs: delayMs || undefined, body }),
    });
  }

  /** Registers a stub in the server's JSON format; returns the {@link RegisteredStub}. */
  async register(stub: object): Promise<RegisteredStub> {
    const r = await this.#send("POST", "/__mokksy/stubs", stub);
    if (r.status !== 201) throw new Error(`Stub rejected: ${r.status} ${await r.text()}`);
    const { id } = (await r.json()) as { id: string };
    return new RegisteredStub(this, id, (stub as { name?: string }).name);
  }

  async removeStub(id: string): Promise<boolean> {
    return (await this.#send("DELETE", `/__mokksy/stubs/${encodeURIComponent(id)}`)).status === 204;
  }

  /** Clears all stubs and the journal, for every client of this server; on a scope, only its own. */
  async reset(): Promise<void> {
    const r = await this.#send("POST", "/__mokksy/reset");
    if (!r.ok) throw new Error(`Reset failed: ${r.status} ${await r.text()}`);
  }

  /** Requests the journal still holds, or only those the stub with `stubId` served. */
  async requests(stubId?: string): Promise<RecordedRequest[]> {
    return this.#journal("requests", stubId);
  }

  /** The events the journal still holds that meet the query, oldest first. */
  async events<E extends Event>(query: EventQuery<E>): Promise<E[]> {
    return (await this.#queryEvents(query, query.afterSeq, 0)).events;
  }

  /**
   * The first event that meets the query, waiting up to `timeout` milliseconds for it.
   *
   * ```ts
   * const event = await mokksy.awaitEvent(EventQuery.request("/payments"));
   * event.request.body("/amount");
   * ```
   */
  async awaitEvent<E extends Event>(query: EventQuery<E>, timeout = DEFAULT_AWAIT): Promise<E> {
    return (await this.awaitEvents(query, 1, timeout))[0];
  }

  /**
   * The first `count` events that meet the query, oldest first, waiting up to `timeout` milliseconds for them.
   * Throws an `AssertionError` listing the latest events when the timeout passes.
   */
  async awaitEvents<E extends Event>(query: EventQuery<E>, count: number, timeout = DEFAULT_AWAIT): Promise<E[]> {
    if (!Number.isInteger(count) || count < 1) throw new RangeError(`count must be a positive integer, got ${count}`);
    requireDuration(timeout);
    const { events, note } = await this.#poll(query, count, timeout, false);
    if (events.length < count) {
      const description = query.toString();
      const what = count === 1 ? `No event ${description}` : `Found ${events.length} of ${count} events ${description}`;
      const message = `${what} within ${timeout}ms; ${await this.#latestEvents()}${note}`;
      throw new AssertionError({ message, actual: events.length, expected: count, operator: "awaitEvents" });
    }
    return events;
  }

  /** Fails on another count of events, or if events that could meet the query were dropped from the journal. */
  async verifyEvents(query: EventQuery, times: number): Promise<void> {
    if (!Number.isInteger(times) || times < 0) throw new TypeError(`times must be a non-negative integer, got ${times}`);
    const { events, note } = await this.#queryEvents(query, query.afterSeq, 0);
    if (events.length !== times || note) {
      const message = `Events ${query.toString()}: expected ${times}, found ${events.length}${eventLines(events)}${note}`;
      throw new AssertionError({ message, actual: events.length, expected: times, operator: "verifyEvents" });
    }
  }

  /**
   * Fails if an event meets the query, now or within `during` milliseconds, or if events that could meet it were
   * dropped from the journal.
   */
  async verifyNoEvents(query: EventQuery, during: number): Promise<void> {
    requireDuration(during);
    const { events, note } = await this.#poll(query, 1, during, true);
    if (events.length > 0 || note) {
      const message = `Expected no event ${query.toString()}${eventLines(events)}${note}`;
      throw new AssertionError({ message, actual: events.length, expected: 0, operator: "verifyNoEvents" });
    }
  }

  /**
   * Fails unless each query has an event recorded after the one matched by the previous query. Other events in between
   * are allowed.
   *
   * ```ts
   * await mokksy.verifyOrder(EventQuery.request("/authorize"), EventQuery.request("/capture"));
   * ```
   */
  async verifyOrder(...queries: EventQuery[]): Promise<void> {
    await this.#inOrder(queries, 0, "verifyOrder");
  }

  /**
   * As {@link verifyOrder}, waiting for events that have not happened yet and returning the matched ones, one per
   * query. All queries share the one `timeout`.
   *
   * ```ts
   * const [request, response] = await mokksy.awaitOrder(
   *   [EventQuery.request("/payments"), EventQuery.response().status(202)]);
   * ```
   */
  async awaitOrder(queries: readonly EventQuery[], timeout = DEFAULT_AWAIT): Promise<Event[]> {
    requireDuration(timeout);
    return this.#inOrder(queries, timeout, "awaitOrder");
  }

  async #inOrder(queries: readonly EventQuery[], timeout: number, operator: string): Promise<Event[]> {
    const deadline = performance.now() + timeout;
    const matched: Event[] = [];
    for (const query of queries) {
      const seq = matched.at(-1)?.seq ?? 0;
      // negative once over: the requests of all queries share the one second of grace
      const left = deadline - performance.now();
      const next = query.afterPosition(Math.max(seq, query.afterSeq));
      // not waiting: the request has no deadline of an elapsed wait
      const { events, note } = timeout === 0
        ? await this.#queryEvents(next, next.afterSeq, 1)
        : await this.#poll(next, 1, left, false);
      if (events.length === 0) {
        const message = `No event ${query.toString()}${seq === 0 ? "" : ` after #${seq}`}`
          + `${timeout === 0 ? "" : ` within ${timeout}ms`}; ${await this.#latestEvents()}`
          + (note && `${note}, so the result is unknown`);
        throw new AssertionError({ message, operator });
      }
      matched.push(events[0]);
    }
    return matched;
  }

  async #queryEvents<E extends Event>(query: EventQuery<E>, after: number, limit: number, signal?: AbortSignal) {
    const r = await this.#send("POST", "/__mokksy/events/query", query.toWire(after, limit), signal);
    if (!r.ok) throw new Error(`Cannot query events: ${r.status} ${await r.text()}`);
    const lastSeq = Number(r.headers.get("mokksy-journal-last-seq") ?? NaN);
    if (!Number.isInteger(lastSeq)) throw new Error("The server sent no valid mokksy-journal-last-seq header");
    const dropped = r.headers.get("mokksy-journal-dropped-through");
    const wires = (await r.json()) as WireEvent[];
    return {
      events: query.filter(wires.map(toEvent)),
      lastSeq,
      note: dropped ? `\nEvents up to #${dropped} were dropped from the journal` : "",
    };
  }

  /**
   * Queries until `count` events meet the query or `timeout` passed before the last query; with `stopOnDrop`, also
   * until events are dropped.
   */
  async #poll<E extends Event>(query: EventQuery<E>, count: number, timeout: number, stopOnDrop: boolean) {
    const deadline = performance.now() + timeout;
    const events: E[] = [];
    let cursor = query.afterSeq;
    let note = "";
    for (;;) {
      const sentAt = performance.now();
      const found = await within(deadline - sentAt,
        (signal) => this.#queryEvents(query, cursor, count - events.length, signal));
      for (const event of found.events) {
        if (events.length >= count) break;
        events.push(event);
      }
      // a later query starts past the drop and no longer reports it
      note ||= found.note;
      if (events.length >= count || (stopOnDrop && note !== "") || sentAt >= deadline) return { events, note };
      // only what arrives from now on: the earlier events are already collected or do not meet the query
      cursor = Math.max(found.lastSeq, cursor);
      await pause(deadline);
    }
  }

  async #latestEvents(): Promise<string> {
    const listed = await within(0, (signal) => this.#queryEvents(EventQuery.any(), 0, 0, signal)).catch(() => undefined);
    if (listed === undefined) return "the events could not be listed";
    return listed.events.length === 0 ? "no events were recorded" : `the latest events:${eventLines(listed.events.slice(-10))}`;
  }

  /** How many requests the stub with `stubId` served; unlike the stub itself, this still counts after it is consumed. */
  async matchCount(stubId: string, signal?: AbortSignal): Promise<number> {
    const r = await this.#send("GET", `/__mokksy/requests?stub=${encodeURIComponent(stubId)}`, undefined, signal);
    try {
      if (!r.ok) throw new Error(`Cannot read requests: ${r.status} ${await r.text()}`);
      const count = r.headers.get("x-mokksy-count");
      if (count === null || !/^\d+$/.test(count)) throw new Error(`The server sent no valid x-mokksy-count header: ${count}`);
      return parseInt(count, 10);
    } finally {
      await r.body?.cancel().catch(() => {});
    }
  }

  /** Requests no stub matched, or only those whose closest stub was `closestStubId`. */
  async unmatchedRequests(closestStubId?: string): Promise<RecordedRequest[]> {
    return this.#journal("unmatched", closestStubId);
  }

  /** {@link unmatchedRequests}, with a line on how many the journal dropped, if any. */
  async unmatchedWithNote(closestStubId?: string, signal?: AbortSignal): Promise<{ entries: RecordedRequest[]; note: string }> {
    return this.#journalPage("unmatched", closestStubId, signal);
  }

  /**
   * Also fails if the journal dropped unmatched requests to keep within its limits. Unmatched WebSocket messages are
   * not counted: use `verifyNoUnexpectedMessages`.
   */
  async verifyNoUnexpectedRequests(): Promise<void> {
    const { entries: unmatched, note } = await this.unmatchedWithNote();
    if (note || unmatched.length) {
      const message = `Unexpected requests:\n${describeMisses(unmatched)}${note}`;
      throw new AssertionError({ message, actual: unmatched.length, expected: 0, operator: "verifyNoUnexpectedRequests" });
    }
  }

  /**
   * Fails if a WebSocket message matched no stub, listing each with its text and the conditions its closest stub
   * failed; also fails if the journal dropped unmatched messages to keep within its limits.
   *
   * ```ts
   * await mokksy.verifyNoUnexpectedMessages();
   * ```
   */
  async verifyNoUnexpectedMessages(): Promise<void> {
    const { entries: unmatched, note } = await this.#journalPage("unmatched/messages", undefined, undefined, "messages");
    if (note || unmatched.length) {
      const message = `Unexpected messages:\n${describeMisses(unmatched)}${note}`;
      throw new AssertionError({ message, actual: unmatched.length, expected: 0, operator: "verifyNoUnexpectedMessages" });
    }
  }

  /** Fails if a registered stub has not matched any request since the journal was last cleared. */
  async verifyNoUnmatchedStubs(): Promise<void> {
    const r = await this.#send("GET", "/__mokksy/stubs");
    if (!r.ok) throw new Error(`Cannot list stubs: ${r.status}`);
    const stubs = (await r.json()) as { id: string; name?: string | null; method?: string | null; path?: string | null; matchCount: number }[];
    const unmatched = stubs.filter((s) => s.matchCount === 0);
    if (unmatched.length) {
      const lines = unmatched.map((s) => `  ${s.id}${s.name ? ` (${s.name})` : ""} ${s.method ?? ""} ${s.path ?? ""}`.trimEnd());
      const message = `Stubs that matched no request:\n${lines.join("\n")}`;
      throw new AssertionError({ message, actual: unmatched.length, expected: 0, operator: "verifyNoUnmatchedStubs" });
    }
  }

  async #journal(endpoint: string, stubId?: string): Promise<RecordedRequest[]> {
    return (await this.#journalPage(endpoint, stubId)).entries;
  }

  /** The entries, and a note on the unmatched ones the journal dropped, as the server reports on `/unmatched`. */
  async #journalPage(endpoint: string, stubId?: string, signal?: AbortSignal, what = "requests"): Promise<{ entries: RecordedRequest[]; note: string }> {
    const filter = stubId === undefined ? "" : `?stub=${encodeURIComponent(stubId)}`;
    const r = await this.#send("GET", `/__mokksy/${endpoint}${filter}`, undefined, signal);
    if (!r.ok) throw new Error(`Cannot read ${endpoint}: ${r.status} ${await r.text()}`);
    const entries = ((await r.json()) as WireJournalEntry[]).map((wire) => new RecordedRequest(wire));
    const dropped = r.headers.get("mokksy-journal-dropped-unmatched");
    return { entries, note: dropped ? `\n${dropped} unmatched ${what} were dropped from the journal` : "" };
  }

  #send(method: string, path: string, body?: object, signal?: AbortSignal): Promise<Response> {
    const url = new URL(this.#root + path);
    if (this.#scope) url.searchParams.set("scope", this.#scope);
    return fetch(url, {
      method,
      headers: { "content-type": "application/json" },
      body: body && finiteJson(body),
      signal,
    });
  }
}

const LIBRARY = new URL(".", import.meta.url).href;

/** The first frame of the stack outside this library: where the test created the builder. */
function callSite({ stack = "" }: Error): string {
  const frames = stack.split("\n").filter((line) => /^\s+at /.test(line));
  return (frames.find((line) => !line.includes(LIBRARY) && !line.includes("node:")) ?? frames[0] ?? "at unknown").trim();
}

function eventLines(events: readonly Event[]): string {
  return events.map((event) => `\n  ${event}`).join("");
}
