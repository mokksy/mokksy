import { A2AStub } from "./a2a.ts";
import { anthropicMessagesApi } from "./anthropic.ts";
import { ChatStub } from "./chat.ts";
import { GeminiStub } from "./gemini.ts";
import { McpStub } from "./mcp.ts";
import { OllamaChatStub, OllamaEmbedStub, OllamaGenerateStub } from "./ollama.ts";
import { EmbeddingsStub, ModerationStub, openaiChatApi, ResponsesStub } from "./openai.ts";

/** Registers stubs and reads the request journal of a running `mokksy`. */
export class MokksyClient {
  /** Where to point the SDK under test. */
  readonly baseUrl: string;
  #root: string;
  #scope: string | undefined;

  constructor(baseUrl: string, scope?: string) {
    this.#root = baseUrl.replace(/\/+$/, "");
    this.#scope = scope;
    this.baseUrl = scope ? `${this.#root}/__scope/${scope}` : this.#root;
  }

  /**
   * A private view of the same server: its stubs answer only requests sent to its `baseUrl`, and its request
   * log, verifications and `reset` cover only those. Call `reset` on it when done.
   */
  scope(): MokksyClient {
    return new MokksyClient(this.#root, crypto.randomUUID());
  }

  /** Like the constructor, but fails right away if nothing is listening. */
  static async connect(baseUrl: string): Promise<MokksyClient> {
    const client = new MokksyClient(baseUrl);
    const health = await fetch(`${client.baseUrl}/__mokksy/health`, { signal: AbortSignal.timeout(5000) })
      .catch((cause) => {
        throw new Error(`Cannot reach mokksy at ${baseUrl}`, { cause });
      });
    if (!health.ok) throw new Error(`Cannot reach mokksy at ${baseUrl}: health check returned ${health.status}`);
    return client;
  }

  openaiChat(): ChatStub {
    return new ChatStub(this, "/v1/chat/completions", openaiChatApi);
  }

  openaiResponses(): ResponsesStub { return new ResponsesStub(this, "/v1/responses"); }
  openaiEmbeddings(): EmbeddingsStub { return new EmbeddingsStub(this, "/v1/embeddings"); }
  openaiModeration(): ModerationStub { return new ModerationStub(this, "/v1/moderations"); }

  anthropicMessages(): ChatStub {
    return new ChatStub(this, "/v1/messages", anthropicMessagesApi);
  }

  /** Ollama `/api/chat`: `replyText` answers `stream: false` (the SDK default); `replyStream` answers `stream: true` or omitted. */
  ollamaChat(): OllamaChatStub { return new OllamaChatStub(this, "/api/chat", "ollama.chat"); }
  /** Ollama `/api/generate`. */
  ollamaGenerate(): OllamaGenerateStub { return new OllamaGenerateStub(this, "/api/generate", "ollama.generate"); }
  /** Ollama `/api/embed`. */
  ollamaEmbed(): OllamaEmbedStub { return new OllamaEmbedStub(this, "/api/embed"); }

  /** Gemini Developer API stubs for `model`; `apiVersion` is the SDK's, `v1beta` by default. */
  gemini(model: string, apiVersion = "v1beta"): GeminiStub {
    return new GeminiStub(this, `/${apiVersion}/models/${model}`, model);
  }

  /** MCP stubs (stateless JSON-RPC; the request `id` is echoed). */
  mcp(path = "/mcp"): McpStub {
    return new McpStub(this, path);
  }

  /** A2A JSON-RPC stubs on `POST <path>`; give each test its own path to share one server. */
  a2a(path = "/"): A2AStub {
    return new A2AStub(this, path);
  }

  /** Serves the agent card at `<prefix>/.well-known/agent-card.json`. */
  agentCard(card: object, prefix = ""): Promise<string> {
    return this.register({
      method: "GET", path: `${prefix}/.well-known/agent-card.json`,
      respond: { kind: "raw", body: JSON.stringify(card) },
    });
  }

  /** Registers a stub in the server's JSON format; returns its id. */
  async register(stub: object): Promise<string> {
    const r = await this.#send("POST", "/__mokksy/stubs", stub);
    if (r.status !== 201) throw new Error(`Stub rejected: ${r.status} ${await r.text()}`);
    return ((await r.json()) as { id: string }).id;
  }

  async removeStub(id: string): Promise<boolean> {
    return (await this.#send("DELETE", `/__mokksy/stubs/${encodeURIComponent(id)}`)).status === 204;
  }

  /** Clears all stubs and the journal, for every client of this server; on a scope, only its own. */
  async reset(): Promise<void> {
    const r = await this.#send("POST", "/__mokksy/reset");
    if (!r.ok) throw new Error(`Reset failed: ${r.status} ${await r.text()}`);
  }

  /** All received requests, or only those the stub with `stubId` served. */
  async requests(stubId?: string): Promise<any[]> {
    const filter = stubId === undefined ? "" : `?stub=${encodeURIComponent(stubId)}`;
    return (await this.#send("GET", `/__mokksy/requests${filter}`)).json() as Promise<any[]>;
  }

  async unmatchedRequests(): Promise<any[]> {
    return (await this.#send("GET", "/__mokksy/unmatched")).json() as Promise<any[]>;
  }

  async verifyNoUnexpectedRequests(): Promise<void> {
    const unmatched = await this.unmatchedRequests();
    if (unmatched.length) throw new Error(`Unexpected requests: ${JSON.stringify(unmatched)}`);
  }

  /** Fails if a registered stub has not matched any request since the journal was last cleared. */
  async verifyNoUnmatchedStubs(): Promise<void> {
    const r = await this.#send("GET", "/__mokksy/stubs");
    if (!r.ok) throw new Error(`Cannot list stubs: ${r.status}`);
    const unmatched = ((await r.json()) as { matchCount: number }[]).filter((s) => s.matchCount === 0);
    if (unmatched.length) throw new Error(`Unmatched stubs: ${JSON.stringify(unmatched)}`);
  }

  #send(method: string, path: string, body?: object): Promise<Response> {
    const url = new URL(this.#root + path);
    if (this.#scope) url.searchParams.set("scope", this.#scope);
    return fetch(url, {
      method,
      headers: { "content-type": "application/json" },
      body: body && JSON.stringify(body),
    });
  }
}
