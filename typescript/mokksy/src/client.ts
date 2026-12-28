import { RegisteredStub, type StubAdmin } from "./stub.ts";
import { AssertionError } from "node:assert";
import { describeMisses, RecordedRequest, type WireJournalEntry } from "./journal.ts";
import { A2AStub } from "./a2a.ts";
import { AnthropicMessagesStub, anthropicMessagesWire } from "./anthropic.ts";
import { ChatStub } from "./chat.ts";
import { GeminiEmbedStub, geminiPath, GeminiStub, type GeminiVertex } from "./gemini.ts";
import { McpStub } from "./mcp.ts";
import { OllamaChatStub, OllamaEmbedStub, OllamaGenerateStub } from "./ollama.ts";
import { EmbeddingsStub, ModerationStub, OpenAIChatStub, openaiChatWire, ResponsesStub } from "./openai.ts";
import { MokksyServer } from "./server.ts";
import { LiveStream, StreamStub } from "./streams.ts";
import type { JsonValue } from "./journal.ts";

/** `MokksyClient` or a subclass with the same constructor; its factories return instances of the class they are called on. */
export interface ClientClass<T extends MokksyClient> {
  new (baseUrl: string, scope?: string): T;
  defaultBinary(): string | undefined;
}

/**
 * Registers stubs and reads the request journal of a running `mokksy`. A subclass may add builders for the kinds of
 * its own server; it must keep this constructor.
 */
export class MokksyClient implements StubAdmin {
  /** Where to point the SDK under test. */
  readonly baseUrl: string;
  #root: string;
  #scope: string | undefined;
  #ownedServer: MokksyServer | undefined;

  constructor(baseUrl: string, scope?: string) {
    let end = baseUrl.length;
    while (end > 0 && baseUrl[end - 1] === "/") end--; // linear, unlike /\/+$/ (CodeQL js/polynomial-redos)
    this.#root = baseUrl.slice(0, end);
    this.#scope = scope;
    this.baseUrl = scope ? `${this.#root}/__scope/${scope}` : this.#root;
  }

  /**
   * A private view of the same server: its stubs answer only requests sent to its `baseUrl`, and its request
   * log, verifications and `reset` cover only those. Call `reset` on it when done.
   */
  scope(): this {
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
  static connect<T extends MokksyClient>(this: ClientClass<T>, baseUrl: string): Promise<T> {
    return MokksyClient.#connect(this, baseUrl);
  }

  static async #connect<T extends MokksyClient>(type: ClientClass<T>, baseUrl: string): Promise<T> {
    const client = new type(baseUrl);
    const health = await fetch(`${client.baseUrl}/__mokksy/health`, { signal: AbortSignal.timeout(5000) })
      .catch((cause) => {
        throw new Error(`Cannot reach mokksy at ${baseUrl}`, { cause });
      });
    if (!health.ok) throw new Error(`Cannot reach mokksy at ${baseUrl}: health check returned ${health.status}`);
    return client;
  }

  /** Connects to the configured URL, or starts a local server. Explicit settings override the environment. */
  static open<T extends MokksyClient>(this: ClientClass<T>, options: { url?: string; binary?: string } = {}): Promise<T> {
    return MokksyClient.#open(this, options);
  }

  static async #open<T extends MokksyClient>(type: ClientClass<T>, options: { url?: string; binary?: string }): Promise<T> {
    // [CLIENT-12]
    const url = options.url ?? process.env.MOKKSY_URL;
    if (url !== undefined) return MokksyClient.#connect(type, url);
    const server = await MokksyServer.start(options.binary ?? process.env.MOKKSY_BIN ?? type.defaultBinary());
    try {
      const client = new type(server.baseUrl);
      client.#ownedServer = server;
      return client;
    } catch (error) {
      server.close();
      throw error;
    }
  }

  static #shared = new Map<ClientClass<MokksyClient>, Promise<MokksyClient>>();
  static #sharedOwners = new Map<ClientClass<MokksyClient>, MokksyClient>();
  static #exitHook = false;

  /**
   * The one server of this process and class, started by `open` on first use and shared by every caller. It stops on
   * `stopShared()` or when the process exits. The returned client's `close()` leaves the server running.
   */
  static async shared<T extends MokksyClient>(this: ClientClass<T>, options: { url?: string; binary?: string } = {}): Promise<T> {
    let shared = MokksyClient.#shared.get(this);
    if (shared === undefined) {
      // Reserve the shared startup before invoking subclass code.
      const starting: Promise<MokksyClient> = Promise.resolve().then(() => MokksyClient.#open(this, options)).then(
        (owner) => {
          owner.#ownedServer?.unref();
          return owner;
        },
        (error) => {
          if (MokksyClient.#shared.get(this) === starting) MokksyClient.#shared.delete(this);
          throw error;
        },
      );
      shared = starting;
      MokksyClient.#shared.set(this, starting);
      if (!MokksyClient.#exitHook) {
        MokksyClient.#exitHook = true;
        // sync: only a kill can run in an exit handler
        process.once("exit", () => MokksyClient.#sharedOwners.forEach((owner) => owner.#closeOwnedServer()));
      }
      starting.then(
        (owner) => {
          if (MokksyClient.#shared.get(this) === starting) MokksyClient.#sharedOwners.set(this, owner);
        },
        () => undefined,
      );
    }
    return new this((await shared).#root);
  }

  /** Stops the server of this class's `shared()`, if it was started; the next `shared()` starts a new one. */
  static async stopShared(): Promise<void> {
    const type = typeof this === "function" ? this : MokksyClient;
    const owner = MokksyClient.#shared.get(type);
    MokksyClient.#shared.delete(type);
    MokksyClient.#sharedOwners.delete(type);
    const client = await owner?.catch(() => undefined);
    if (client !== undefined) client.#closeOwnedServer();
  }

  /** Stops the server started by `open`; remote servers remain running. A no-op on scopes: close the parent. */
  close(): void {
    this.#closeOwnedServer();
  }

  #closeOwnedServer(): void {
    this.#ownedServer?.close();
    this.#ownedServer = undefined;
  }

  [Symbol.dispose](): void {
    this.close();
  }

  openaiChat(): OpenAIChatStub {
    return new OpenAIChatStub(this, "/v1/chat/completions", openaiChatWire);
  }

  openaiResponses(): ResponsesStub { return new ResponsesStub(this, "/v1/responses"); }
  openaiEmbeddings(): EmbeddingsStub { return new EmbeddingsStub(this, "/v1/embeddings"); }
  openaiModeration(): ModerationStub { return new ModerationStub(this, "/v1/moderations"); }

  anthropicMessages(): AnthropicMessagesStub {
    return new AnthropicMessagesStub(this, "/v1/messages", anthropicMessagesWire);
  }

  /** Ollama `/api/chat`: `replyText` answers `stream: false` (the SDK default); `replyStream` answers `stream: true` or omitted. */
  ollamaChat(): OllamaChatStub { return new OllamaChatStub(this, "/api/chat", "ollama.chat"); }
  /** Ollama `/api/generate`. */
  ollamaGenerate(): OllamaGenerateStub { return new OllamaGenerateStub(this, "/api/generate", "ollama.generate"); }
  /** Ollama `/api/embed`. */
  ollamaEmbed(): OllamaEmbedStub { return new OllamaEmbedStub(this, "/api/embed"); }

  /**
   * Gemini stubs for `model`: the Developer API, or Vertex AI when `vertex` is given.
   * `apiVersion` is the SDK's, `v1` by default, or `v1beta1` on Vertex AI.
   */
  gemini(model: string, apiVersion?: string, vertex?: GeminiVertex): GeminiStub {
    return new GeminiStub(this, geminiPath(model, apiVersion, vertex), model);
  }

  /** Gemini embedding stubs; the arguments are those of `gemini`. */
  geminiEmbed(model: string, apiVersion?: string, vertex?: GeminiVertex): GeminiEmbedStub {
    return new GeminiEmbedStub(this, geminiPath(model, apiVersion, vertex));
  }

  /** MCP stubs (stateless JSON-RPC; the request `id` is echoed). */
  mcp(path = "/mcp"): McpStub {
    return new McpStub(this, path);
  }

  /** A streaming stub for any POST endpoint. */
  stream(path: string): StreamStub { return new StreamStub(this, path); }

  /** Waits up to `timeout` milliseconds for a client to open a live stream on `path`. */
  async awaitLiveStream(path: string, timeout: number): Promise<LiveStream> {
    if (!Number.isFinite(timeout) || timeout < 0) throw new RangeError("timeout must be a non-negative finite number");
    const deadline = performance.now() + timeout;
    while (performance.now() < deadline) {
      const remaining = deadline - performance.now();
      let streams: { id: string }[];
      try {
        const r = await this.#send("GET", `/__mokksy/streams?path=${encodeURIComponent(path)}`, undefined,
          AbortSignal.timeout(Math.max(1, Math.ceil(Math.min(remaining, 2_147_483_647)))));
        if (!r.ok) throw new Error(`Cannot list streams: ${r.status} ${await r.text()}`);
        streams = await r.json() as { id: string }[];
        if (performance.now() >= deadline) break;
      } catch (cause) {
        if (cause instanceof DOMException && cause.name === "TimeoutError") {
          if (performance.now() < deadline) continue;
          break;
        }
        throw cause;
      }
      if (streams.length > 0) {
        return new LiveStream({
          sendStreamCommand: (id, action, data, event) => this.#streamCommand(id, action, data, event),
        }, streams[0].id);
      }
      await new Promise((resolve) => setTimeout(resolve, Math.min(20, Math.max(0, deadline - performance.now()))));
    }
    throw new Error(`No live stream opened on ${path} within ${timeout}ms`);
  }

  async #streamCommand(id: string, action: string, data?: JsonValue, event?: string): Promise<void> {
    const r = await this.#send("POST", `/__mokksy/streams/${encodeURIComponent(id)}/commands`, {
      action, ...(data !== undefined && { data }), ...(event !== undefined && { event }),
    });
    if (r.status !== 204) throw new Error(`Stream command rejected: ${r.status} ${await r.text()}`);
  }

  /** A2A JSON-RPC stubs on `POST <path>`; give each test its own path to share one server. */
  a2a(path = "/"): A2AStub {
    return new A2AStub(this, path);
  }

  /** Serves the agent card at `<prefix>/.well-known/agent-card.json`. */
  agentCard(card: object, prefix = ""): Promise<RegisteredStub> {
    return this.register({
      method: "GET", path: `${prefix}/.well-known/agent-card.json`,
      respond: { kind: "raw", body: JSON.stringify(card) },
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

  /** How many requests the stub with `stubId` served; unlike the stub itself, this still counts after it is consumed. */
  async matchCount(stubId: string): Promise<number> {
    const r = await this.#send("GET", `/__mokksy/requests?stub=${encodeURIComponent(stubId)}`);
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
  async unmatchedWithNote(closestStubId?: string): Promise<{ entries: RecordedRequest[]; note: string }> {
    return this.#journalPage("unmatched", closestStubId);
  }

  /** Also fails if the journal dropped unmatched requests to keep within its limits. */
  async verifyNoUnexpectedRequests(): Promise<void> {
    const { entries: unmatched, note } = await this.unmatchedWithNote();
    if (note || unmatched.length) {
      const message = `Unexpected requests:\n${describeMisses(unmatched)}${note}`;
      throw new AssertionError({ message, actual: unmatched.length, expected: 0, operator: "verifyNoUnexpectedRequests" });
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
  async #journalPage(endpoint: string, stubId?: string): Promise<{ entries: RecordedRequest[]; note: string }> {
    const filter = stubId === undefined ? "" : `?stub=${encodeURIComponent(stubId)}`;
    const r = await this.#send("GET", `/__mokksy/${endpoint}${filter}`);
    if (!r.ok) throw new Error(`Cannot read ${endpoint}: ${r.status} ${await r.text()}`);
    const entries = ((await r.json()) as WireJournalEntry[]).map((wire) => new RecordedRequest(wire));
    const dropped = r.headers.get("mokksy-journal-dropped-unmatched");
    return { entries, note: dropped ? `\n${dropped} unmatched requests were dropped from the journal` : "" };
  }

  #send(method: string, path: string, body?: object, signal?: AbortSignal): Promise<Response> {
    const url = new URL(this.#root + path);
    if (this.#scope) url.searchParams.set("scope", this.#scope);
    return fetch(url, {
      method,
      headers: { "content-type": "application/json" },
      body: body && JSON.stringify(body),
      signal,
    });
  }
}
