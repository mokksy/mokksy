export type JsonValue = null | boolean | number | string | readonly JsonValue[] | JsonObject;
export type JsonObject = { readonly [key: string]: JsonValue };

/** The stub that came closest to an unmatched request, and the conditions it failed. */
export type ClosestStub = { readonly id: string; readonly name?: string | null; readonly failed: readonly string[] };

/** A journal entry as the server sends it. */
export type WireJournalEntry = {
  method: string;
  path: string;
  headers: Record<string, string>;
  query?: string | null;
  body: JsonValue;
  bodyText?: string | null;
  bodyBase64?: string | null;
  matchedStub?: string | null;
  scope?: string | null;
  closestStub?: ClosestStub;
  receivedAtMs: number;
  binary?: boolean;
};

/** A request in the server's journal, as sent by `GET /__mokksy/requests` and `/__mokksy/unmatched`. */
export class RecordedRequest {
  readonly method: string;
  readonly path: string;
  readonly headers: Readonly<Record<string, string>>;
  readonly query: string | null;
  /** Id of the stub that served the request; `null` if none did. */
  readonly matchedStub: string | null;
  /** Scope the request was sent to, if any. */
  readonly scope: string | null;
  /** For an unmatched request, the stub that came closest. */
  readonly closestStub?: ClosestStub;
  readonly receivedAtMs: number;
  /** Whether a WebSocket message was a binary frame rather than a text one; `null` for anything else. */
  readonly binary: boolean | null;
  #body: JsonValue;
  #bodyText: string | null;
  #bodyBase64: string | null;

  /** @internal Built by {@link MokksyClient} from the server's answer. */
  constructor(wire: WireJournalEntry) {
    this.method = wire.method;
    this.path = wire.path;
    this.headers = wire.headers;
    this.query = wire.query ?? null;
    this.#body = wire.body;
    this.#bodyText = wire.bodyText ?? null;
    this.#bodyBase64 = wire.bodyBase64 ?? null;
    this.matchedStub = wire.matchedStub ?? null;
    this.scope = wire.scope ?? null;
    this.closestStub = wire.closestStub;
    this.receivedAtMs = wire.receivedAtMs;
    this.binary = wire.binary ?? null;
  }

  /** The body exactly as received, also a binary WebSocket message; empty without a body. */
  bodyBytes(): Uint8Array {
    if (this.#bodyBase64 !== null) return new Uint8Array(Buffer.from(this.#bodyBase64, "base64"));
    return new TextEncoder().encode(this.#bodyText ?? "");
  }

  /** The parsed request body. */
  body(): JsonValue;
  /** The body value at an RFC 6901 JSON pointer such as `/messages/0/content`; `undefined` if absent. */
  body(pointer: string): JsonValue | undefined;
  body(pointer?: string): JsonValue | undefined {
    if (pointer === undefined || pointer === "") return this.#body;
    if (!pointer.startsWith("/")) throw new Error(`Not a JSON pointer: "${pointer}"`);
    let value: JsonValue | undefined = this.#body;
    for (const token of pointer.slice(1).split("/")) {
      if (/~(?![01])/.test(token)) return undefined;
      const key = token.replaceAll("~1", "/").replaceAll("~0", "~");
      if (Array.isArray(value)) {
        value = /^(0|[1-9]\d*)$/.test(key) ? value[Number(key)] : undefined;
      } else if (typeof value === "object" && value !== null && Object.hasOwn(value, key)) {
        value = (value as Record<string, JsonValue>)[key];
      } else {
        return undefined;
      }
      if (value === undefined) return undefined;
    }
    return value;
  }
}

/** One `METHOD path` line per request, each followed by the conditions its closest stub failed. */
function excerpt(r: RecordedRequest): string {
  const text = new TextDecoder().decode(r.bodyBytes());
  return text.length <= 200 ? text : `${text.slice(0, 200)}…`;
}

export function describeMisses(requests: readonly RecordedRequest[]): string {
  return requests
    .flatMap((r) => [
      // a message is told apart by its text, not by the handshake's method and path
      `  ${r.method} ${r.path}${r.query ? `?${r.query}` : ""}${r.binary === null ? "" : ` ${excerpt(r)}`}`,
      ...(r.closestStub?.failed ?? []).map((f) => `    - ${f}`),
    ])
    .join("\n");
}
