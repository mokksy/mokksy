import { PlainStub } from "./http.ts";
import type { JsonValue } from "./journal.ts";
import { defined, requireCount, requireInteger, type ReplyOptions } from "./reply.ts";
import type { LiveAdmin, LiveStub, RegisteredStub, StubRegistry } from "./stub.ts";

type Framing = "ndjson" | "raw";

/** The fields of one server-sent event besides its data. */
export type SseFields = {
  /** The `event:` name. */
  event?: string;
  /** The `id:` field; an empty one resets the client's last event ID. */
  id?: string;
  /** The `retry:` field, how long the client waits before it reconnects. */
  retryMs?: number;
};

/** The fields that are set, for a step or a live command; JSON would send a `NaN` retry time as `null`. */
function sseFields({ event, id, retryMs }: SseFields): Record<string, unknown> {
  if (retryMs !== undefined) requireCount(retryMs, "retryMs");
  return defined({ event, id, retryMs });
}

/** The steps of a script and the pause between them; every change returns a new script. */
abstract class Script {
  protected readonly recorded: readonly Record<string, unknown>[] = [];
  /** The pause between two steps. */
  readonly chunkDelayMs?: number;

  constructor({ chunkDelayMs }: { chunkDelayMs?: number } = {}) {
    if (chunkDelayMs !== undefined) requireCount(chunkDelayMs, "chunkDelayMs");
    this.chunkDelayMs = chunkDelayMs;
  }

  steps(): object[] { return this.recorded.map((step) => ({ ...step })); }

  protected step(step: Record<string, unknown>, delayMs = 0, fields: SseFields = {}): this {
    requireCount(delayMs, "delayMs");
    if (delayMs !== 0) step.delayMs = delayMs;
    Object.assign(step, sseFields(fields));
    return Object.assign(Object.create(Object.getPrototypeOf(this)), this, { recorded: [...this.recorded, step] });
  }
}

/** The payload of a step or command: text as it is, bytes as base64. */
const payload = (data: string | Uint8Array): Record<string, unknown> =>
  typeof data === "string" ? { data } : { dataBase64: Buffer.from(data).toString("base64") };

/** A script after `close` or `abort`: ready to reply with, with no further steps. */
export abstract class EndedScript extends Script {
  // keeps a script of one protocol from being taken for the other
  declare protected readonly isStreamScript: true;
}

/**
 * Messages, errors and how it ends, each step after its own `delayMs`. Immutable: every step returns a new script.
 *
 * On a WebSocket `send` is a text frame, `sendBytes` a binary one, `close` sends the close frame and `error` and
 * `sendRaw` are rejected.
 */
export class StreamScript extends EndedScript {
  send(data: JsonValue, { delayMs }: ReplyOptions = {}): this {
    return this.step({ action: "send", data }, delayMs);
  }

  /** Sends `data` as it is; a binary frame on a WebSocket. */
  sendBytes(data: Uint8Array, { delayMs }: ReplyOptions = {}): this {
    return this.step({ action: "send", ...payload(data) }, delayMs);
  }

  /** Writes `data` without the framing, to break the protocol. A WebSocket rejects it. */
  sendRaw(data: string | Uint8Array, { delayMs }: ReplyOptions = {}): this {
    return this.step({ action: "raw", ...payload(data) }, delayMs);
  }

  error(message: string, { delayMs }: ReplyOptions = {}): this {
    return this.step({ action: "error", data: message }, delayMs);
  }

  /** Closes a WebSocket, with an optional code and reason. HTTP streams reject it. */
  close({ code, reason, delayMs }: ReplyOptions & { code?: number; reason?: string } = {}): EndedScript {
    if (code !== undefined) requireInteger(code, "code");
    return this.step({ action: "close", code, reason }, delayMs);
  }

  abort({ delayMs }: ReplyOptions = {}): EndedScript {
    return this.step({ action: "abort" }, delayMs);
  }
}

/** An SSE script after `abort`: ready to reply with, with no further steps. */
export abstract class EndedSseScript extends Script {
  declare protected readonly isSseScript: true;
}

/**
 * Scripted server-sent events: events, comments, errors and raw bytes, each step after its own `delayMs`. Immutable:
 * every step returns a new script.
 *
 * ```ts
 * new SseScript()
 *   .comment("keep-alive")
 *   .send({ text: "Hel" }, { event: "delta", id: "1" })
 *   .sendRaw('data: {"cut off') // broken on purpose
 *   .abort();
 * ```
 */
export class SseScript extends EndedSseScript {
  send(data: JsonValue, { delayMs, ...fields }: ReplyOptions & SseFields = {}): this {
    return this.step({ action: "send", data }, delayMs, fields);
  }

  /** Sends an event whose data is these bytes. */
  sendBytes(data: Uint8Array, { delayMs, ...fields }: ReplyOptions & SseFields = {}): this {
    return this.step({ action: "send", ...payload(data) }, delayMs, fields);
  }

  /** Writes `data` as it is, outside any event, to break the protocol. */
  sendRaw(data: string | Uint8Array, { delayMs }: ReplyOptions = {}): this {
    return this.step({ action: "raw", ...payload(data) }, delayMs);
  }

  /** Writes `text` as comment lines, such as a keep-alive. */
  comment(text: string, { delayMs }: ReplyOptions = {}): this {
    return this.step({ action: "comment", data: text }, delayMs);
  }

  /** Sends an `error` event and keeps streaming. */
  error(message: string, { delayMs, ...fields }: ReplyOptions & SseFields = {}): this {
    return this.step({ action: "error", data: message }, delayMs, fields);
  }

  abort({ delayMs }: ReplyOptions = {}): EndedSseScript {
    return this.step({ action: "abort" }, delayMs);
  }
}

/** A stub that answers with a stream: a script `S`, or a connection `C` the test drives. */
export abstract class StreamingStub<S extends EndedScript | EndedSseScript, C> extends PlainStub {
  protected abstract readonly scriptKind: string;
  protected abstract readonly liveKind: string;
  protected abstract connection(admin: LiveAdmin, id: string): C;

  protected framingFields(): { framing?: Framing } {
    return {};
  }

  replyScript(script: S, options?: ReplyOptions): Promise<RegisteredStub> {
    return this.answer(this.scriptKind,
      { ...options, chunkDelayMs: script.chunkDelayMs, steps: script.steps(), ...this.framingFields() });
  }

  /** Holds the connection open; {@link LiveStub.awaitConnection} returns it once the client has connected. */
  async replyLive(options?: ReplyOptions): Promise<LiveStub<C>> {
    const stub = await this.answer(this.liveKind, { ...options, ...this.framingFields() });
    return this.registry.live(stub, (admin, id) => this.connection(admin, id));
  }
}

/** A streaming POST stub with NDJSON or raw framing; see {@link SseStub} for server-sent events. */
export class StreamStub extends StreamingStub<EndedScript, LiveStream> {
  private readonly frame: Framing = "raw";
  protected readonly scriptKind = "stream";
  protected readonly liveKind = "live";

  constructor(registry: StubRegistry, path: string) {
    super(registry, path);
  }

  framing(framing: Framing): this { return this.copy({ frame: framing }); }

  protected override framingFields() {
    return this.frame === "raw" ? {} : { framing: this.frame };
  }

  protected connection(admin: LiveAdmin, id: string): LiveStream {
    return new LiveStream(admin, id);
  }
}

/**
 * A server-sent events endpoint. It matches any HTTP method, so it serves both `EventSource` and APIs that stream over
 * POST. It matches any method, so restrict it with a matcher, such as `.header("accept", "text/event-stream")`, when the
 * path also serves other requests.
 *
 * ```ts
 * await mokksy.sse("/events").replyScript(new SseScript().send("hi", { id: "1" }));
 * ```
 */
export class SseStub extends StreamingStub<EndedSseScript, LiveSse> {
  protected readonly scriptKind = "sse";
  protected readonly liveKind = "sse.live";

  constructor(registry: StubRegistry, path: string) {
    super(registry, path, null);
  }

  protected connection(admin: LiveAdmin, id: string): LiveSse {
    return new LiveSse(admin, id);
  }
}

/** An open connection held by a live stub; what is sent here goes straight to the client. */
export class LiveStream {
  readonly id: string;
  #admin: LiveAdmin;

  constructor(admin: LiveAdmin, id: string) {
    this.#admin = admin;
    this.id = id;
  }

  send(data: JsonValue): Promise<this> { return this.command({ action: "send", data }); }

  /** Writes `data` without the framing, to break the protocol. */
  sendRaw(data: string | Uint8Array): Promise<this> { return this.command({ action: "raw", ...payload(data) }); }

  /** Sends an error message (an SSE `error` event on SSE) and keeps the stream open. */
  error(message: string): Promise<this> { return this.command({ action: "error", data: message }); }

  async close(): Promise<void> { await this.command({ action: "close" }); }
  async abort(): Promise<void> { await this.command({ action: "abort" }); }

  protected async command(command: object): Promise<this> {
    await this.#admin.streamCommand(this.id, command);
    return this;
  }
}

/** An open SSE connection: a {@link LiveStream} that also takes event fields and comments. */
export class LiveSse extends LiveStream {
  override async send(data: JsonValue, fields: SseFields = {}): Promise<this> {
    return this.command({ action: "send", data, ...sseFields(fields) });
  }

  override async error(message: string, fields: SseFields = {}): Promise<this> {
    return this.command({ action: "error", data: message, ...sseFields(fields) });
  }

  /** Writes `text` as comment lines, such as a keep-alive. */
  comment(text: string): Promise<this> { return this.command({ action: "comment", data: text }); }
}
