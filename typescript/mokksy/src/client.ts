type Fields = Record<string, unknown>;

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
    return new ChatStub(this, "/v1/chat/completions", {
      kind: "openai.chat", finishKey: "finishReason",
      systemPath: "/messages/[role=system]/content", maxTokensPath: "/max_completion_tokens",
    });
  }

  openaiResponses(): ResponsesStub { return new ResponsesStub(this, "/v1/responses"); }
  openaiEmbeddings(): EmbeddingsStub { return new EmbeddingsStub(this, "/v1/embeddings"); }
  openaiModeration(): ModerationStub { return new ModerationStub(this, "/v1/moderations"); }

  anthropicMessages(): ChatStub {
    return new ChatStub(this, "/v1/messages", {
      kind: "anthropic.messages", finishKey: "stopReason", systemPath: "/system", maxTokensPath: "/max_tokens",
    });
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

/** A `POST` stub under construction; a `reply*` method registers it and returns its id. */
class Stub {
  #client: MokksyClient;
  #path: string;
  #match: object[] = [];
  #headers: Record<string, string> = {};
  #once = false;
  #delayMs = 0;
  #chunkDelayMs = 0;

  constructor(client: MokksyClient, path: string) {
    this.#client = client;
    this.#path = path;
  }

  /** `path` is a JSON pointer into the request body, with `*` and `[key=value]` filters. */
  matchEquals(path: string, equals: unknown): this { this.#match.push({ path, equals }); return this; }
  matchContains(path: string, contains: string): this { this.#match.push({ path, contains }); return this; }
  /** Matches a number within `epsilon` (default `1e-6`) of `near`, tolerating float rounding such as `0.7` sent as an f32. */
  matchNear(path: string, near: number, epsilon?: number): this {
    this.#match.push({ path, near, ...(epsilon !== undefined && { epsilon }) });
    return this;
  }
  /** Requires a request header with exactly this value; the name is case-insensitive. */
  header(name: string, value: string): this { this.#headers[name] = value; return this; }
  delay(ms: number): this { this.#delayMs = ms; return this; }
  delayBetweenChunks(ms: number): this { this.#chunkDelayMs = ms; return this; }
  /** Serve a single request, then remove the stub. */
  once(): this { this.#once = true; return this; }

  replyError(status: number, body: string, contentType = "application/json"): Promise<string> {
    return this.reply("raw", { status, body, contentType });
  }

  protected reply(kind: string, fields: Fields, pathSuffix = "", extraMatch: object[] = []): Promise<string> {
    return this.#client.register({
      method: "POST", path: this.#path + pathSuffix, headers: this.#headers, match: [...this.#match, ...extraMatch], once: this.#once,
      respond: { kind, delayMs: this.#delayMs, chunkDelayMs: this.#chunkDelayMs, ...fields },
    });
  }
}

type ChatApi = { kind: string; finishKey: string; systemPath: string; maxTokensPath: string };

/** OpenAI chat completions or Anthropic messages. */
export class ChatStub extends Stub {
  #api: ChatApi;
  #finish: Fields = {};
  #toolCalls: object[] = [];

  constructor(client: MokksyClient, path: string, api: ChatApi) {
    super(client, path);
    this.#api = api;
  }

  model(v: string) { return this.matchEquals("/model", v); }
  temperature(v: number) { return this.matchEquals("/temperature", v); }
  seed(v: number) { return this.matchEquals("/seed", v); }
  topP(v: number) { return this.matchEquals("/top_p", v); }
  maxTokens(v: number) { return this.matchEquals(this.#api.maxTokensPath, v); }
  userMessageContains(text: string) { return this.matchContains("/messages/[role=user]/content", text); }
  systemMessageContains(text: string) { return this.matchContains(this.#api.systemPath, text); }
  finishReason(v: string) { this.#finish = { [this.#api.finishKey]: v }; return this; }

  /** Adds a tool call to the reply; the finish reason follows unless `finishReason` is set. */
  toolCall(name: string, args: object) { this.#toolCalls.push({ name, arguments: args }); return this; }

  replyText(text: string) { return this.reply(this.#api.kind, { text, ...this.#options() }); }
  /** Replies with the tool calls and no text. For a stream, use `replyStream([])`. */
  replyToolCalls() { return this.reply(this.#api.kind, this.#options()); }
  replyStream(chunks: string[]) { return this.reply(`${this.#api.kind}.stream`, { chunks, ...this.#options() }); }

  #options(): Fields {
    return { ...this.#finish, ...(this.#toolCalls.length > 0 && { toolCalls: this.#toolCalls }) };
  }
}

/** Gemini `generateContent` and `streamGenerateContent`; the model is part of the path. */
export class GeminiStub extends Stub {
  #model: string;
  #finish: Fields = {};
  #functionCalls: object[] = [];

  constructor(client: MokksyClient, path: string, model: string) {
    super(client, path);
    this.#model = model;
  }

  temperature(v: number) { return this.matchNear("/generationConfig/temperature", v); }
  topP(v: number) { return this.matchNear("/generationConfig/topP", v); }
  topK(v: number) { return this.matchNear("/generationConfig/topK", v); }
  seed(v: number) { return this.matchEquals("/generationConfig/seed", v); }
  maxOutputTokens(v: number) { return this.matchEquals("/generationConfig/maxOutputTokens", v); }
  systemMessageContains(text: string) { return this.matchContains("/systemInstruction", text); }
  userMessageContains(text: string) { return this.matchContains("/contents/[role=user]/parts", text); }
  /** `STOP` by default; any other `FinishReason` name, e.g. `MAX_TOKENS`. */
  finishReason(v: string) { this.#finish = { finishReason: v }; return this; }

  /** Adds a function call to the reply (`args` is an object); a stream sends it in its final chunk. */
  functionCall(name: string, args: object) { this.#functionCalls.push({ name, args }); return this; }

  replyText(text: string) {
    return this.reply("gemini.generate", { text, ...this.#options() }, ":generateContent");
  }
  /** Replies with the function calls and no text. For a stream, use `replyStream([])`. */
  replyFunctionCalls() {
    return this.reply("gemini.generate", this.#options(), ":generateContent");
  }
  /** Answers `generateContent`. */
  override replyError(status: number, body: string, contentType = "application/json") {
    return this.reply("raw", { status, body, contentType }, ":generateContent");
  }
  /** The server appends an empty-text chunk that carries the finish reason. */
  replyStream(chunks: string[]) {
    return this.reply("gemini.generate.stream", { chunks, ...this.#options() }, ":streamGenerateContent");
  }

  #options(): Fields {
    return { model: this.#model, ...this.#finish, ...(this.#functionCalls.length > 0 && { functionCalls: [...this.#functionCalls] }) };
  }
}

/** Ollama chat and generate: `replyText` answers `stream: false`, `replyStream` answers `stream: true` or omitted. */
abstract class OllamaStub extends Stub {
  #kind: string;

  constructor(client: MokksyClient, path: string, kind: string) {
    super(client, path);
    this.#kind = kind;
  }

  model(v: string) { return this.matchEquals("/model", v); }
  temperature(v: number) { return this.matchNear("/options/temperature", v); }
  topP(v: number) { return this.matchNear("/options/top_p", v); }
  topK(v: number) { return this.matchEquals("/options/top_k", v); }
  seed(v: number) { return this.matchEquals("/options/seed", v); }
  maxTokens(v: number) { return this.matchEquals("/options/num_predict", v); }

  protected fields(): Fields { return {}; }

  replyText(text: string) {
    return this.reply(this.#kind, { text, ...this.fields() }, "", [{ path: "/stream", equals: false }]);
  }
  /** NDJSON: one line per chunk, then a final line with `done: true`. */
  replyStream(chunks: string[]) {
    return this.reply(`${this.#kind}.stream`, { chunks, ...this.fields() });
  }
}

/** Ollama `/api/chat`. */
export class OllamaChatStub extends OllamaStub {
  #toolCalls: object[] = [];

  userMessageContains(text: string) { return this.matchContains("/messages/[role=user]/content", text); }
  systemMessageContains(text: string) { return this.matchContains("/messages/[role=system]/content", text); }
  /** Adds a native tool call (`arguments` is an object); sent with the reply, or before the final line of a stream. */
  toolCall(name: string, args: object) { this.#toolCalls.push({ function: { name, arguments: args } }); return this; }

  /** Replies with the tool calls and empty content; answers only `stream: false`. For a stream, use `replyStream([])`. */
  replyToolCalls() { return this.replyText(""); }

  protected override fields(): Fields { return this.#toolCalls.length > 0 ? { toolCalls: this.#toolCalls } : {}; }
}

/** Ollama `/api/generate`. */
export class OllamaGenerateStub extends OllamaStub {
  promptContains(text: string) { return this.matchContains("/prompt", text); }
  systemContains(text: string) { return this.matchContains("/system", text); }
}

/** Ollama `/api/embed`. */
export class OllamaEmbedStub extends Stub {
  model(v: string) { return this.matchEquals("/model", v); }
  inputContains(text: string) { return this.matchContains("/input", text); }

  /** Replies with these vectors in order as `embeddings`. */
  replyEmbeddings(...vectors: number[][]) { return this.reply("ollama.embed", { embeddings: vectors }); }
}

/** OpenAI Responses API. */
export class ResponsesStub extends Stub {
  model(v: string) { return this.matchEquals("/model", v); }
  temperature(v: number) { return this.matchEquals("/temperature", v); }
  maxOutputTokens(v: number) { return this.matchEquals("/max_output_tokens", v); }
  instructionsContains(text: string) { return this.matchContains("/instructions", text); }
  /** Any string under `input` matches: text, image URL, file id or name. */
  inputContains(text: string) { return this.matchContains("/input", text); }
  userMessageContains(text: string) { return this.inputContains(text); }

  replyText(text: string) { return this.reply("openai.responses", { text }); }
  /** SSE events (`response.output_text.delta` per chunk); answers only `stream: true`. */
  replyStream(chunks: string[]) {
    return this.reply("openai.responses.stream", { chunks }, "", [{ path: "/stream", equals: true }]);
  }
}

/** OpenAI embeddings. */
export class EmbeddingsStub extends Stub {
  model(v: string) { return this.matchEquals("/model", v); }
  inputContains(text: string) { return this.matchContains("/input", text); }

  /** Replies with these vectors in order as `data[i].embedding`; base64-encoded if the request asks for it, else floats. */
  replyEmbeddings(...vectors: number[][]) { return this.reply("openai.embeddings", { embeddings: vectors }); }
}

/** OpenAI moderation: the categories given are flagged; the rest are not. */
export class ModerationStub extends Stub {
  #categories: object[] = [];

  model(v: string) { return this.matchEquals("/model", v); }
  inputContains(text: string) { return this.matchContains("/input", text); }
  category(name: string, score: number, inputTypes?: string[]) {
    this.#categories.push({ name, score, ...(inputTypes && { inputTypes }) });
    return this;
  }

  replyFlagged(flagged: boolean) { return this.reply("openai.moderation", { flagged, categories: this.#categories }); }
}

/** MCP: match a JSON-RPC method and params, supply the `result`. */
export class McpStub extends Stub {
  method(v: string) { return this.matchEquals("/method", v); }
  toolName(v: string) { return this.matchEquals("/params/name", v); }
  promptName(v: string) { return this.matchEquals("/params/name", v); }
  resourceUri(v: string) { return this.matchEquals("/params/uri", v); }

  replyResult(result: unknown) { return this.reply("mcp.result", { result }); }
  replyResultAsSse(result: unknown) { return this.reply("mcp.result.sse", { result }); }
  replyToolText(text: string) { return this.replyResult({ content: [{ type: "text", text }], isError: false }); }
  replyRpcError(code: number, message: string) { return this.reply("mcp.error", { code, message }); }
}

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
