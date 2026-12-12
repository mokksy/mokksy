export type Fields = Record<string, unknown>;

/** The one thing a stub needs from the client: registering itself in the server's JSON format. */
export interface StubRegistry {
  register(stub: object): Promise<string>;
}

/** A `POST` stub under construction; a `reply*` method registers it and returns its id. */
export class Stub {
  #client: StubRegistry;
  #path: string;
  #match: object[] = [];
  #headers = new Map<string, string>();
  #once = false;
  #delayMs = 0;
  #chunkDelayMs = 0;

  constructor(client: StubRegistry, path: string) {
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
  header(name: string, value: string): this { this.#headers.set(name, value); return this; }
  delay(ms: number): this { this.#delayMs = ms; return this; }
  delayBetweenChunks(ms: number): this { this.#chunkDelayMs = ms; return this; }
  /** Serve a single request, then remove the stub. */
  once(): this { this.#once = true; return this; }

  replyError(status: number, body: string, contentType = "application/json"): Promise<string> {
    return this.reply("raw", { status, body, contentType });
  }

  protected reply(kind: string, fields: Fields, pathSuffix = "", extraMatch: object[] = []): Promise<string> {
    return this.#client.register({
      method: "POST", path: this.#path + pathSuffix, headers: Object.fromEntries(this.#headers),
      match: [...this.#match, ...extraMatch], once: this.#once,
      respond: { kind, delayMs: this.#delayMs, chunkDelayMs: this.#chunkDelayMs, ...fields },
    });
  }
}
