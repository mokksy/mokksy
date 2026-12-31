import { PlainStub } from "./http.ts";
import type { JsonValue } from "./journal.ts";
import { requireCount, requireInteger, type ReplyOptions } from "./reply.ts";
import type { RegisteredStub, StubRegistry } from "./stub.ts";

type Framing = "sse" | "ndjson" | "raw";

/** A script after `close` or `abort`: ready to reply with, with no further steps. */
export abstract class EndedScript {
  protected readonly recorded: readonly Record<string, unknown>[] = [];
  /** The pause between two steps. */
  readonly chunkDelayMs?: number;

  constructor({ chunkDelayMs }: { chunkDelayMs?: number } = {}) {
    if (chunkDelayMs !== undefined) requireCount(chunkDelayMs, "chunkDelayMs");
    this.chunkDelayMs = chunkDelayMs;
  }

  steps(): object[] { return this.recorded.map((step) => ({ ...step })); }
}

/**
 * Messages, errors and how it ends, each step after its own `delayMs`. Immutable: every step returns a new script.
 *
 * On a WebSocket `send` is a text frame, `sendBytes` a binary one, `close` sends the close frame and `error` is
 * rejected.
 */
export class StreamScript extends EndedScript {
  send(data: JsonValue, { delayMs, event }: ReplyOptions & { event?: string } = {}): this {
    return this.step({ action: "send", data }, delayMs, event);
  }

  /** Sends `data` as it is; a binary frame on a WebSocket. */
  sendBytes(data: Uint8Array, { delayMs }: ReplyOptions = {}): this {
    return this.step({ action: "send", dataBase64: Buffer.from(data).toString("base64") }, delayMs);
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

  private step(step: Record<string, unknown>, delayMs = 0, event?: string): this {
    requireCount(delayMs, "delayMs");
    if (delayMs !== 0) step.delayMs = delayMs;
    if (event !== undefined) step.event = event;
    return Object.assign(Object.create(Object.getPrototypeOf(this)), this, { recorded: [...this.recorded, step] });
  }
}

/** A streaming POST stub: a scripted stream or a live one driven from the test. */
export class StreamStub extends PlainStub {
  private readonly frame: Framing = "sse";

  constructor(registry: StubRegistry, path: string) {
    super(registry, path);
  }

  framing(framing: Framing): this { return this.copy({ frame: framing }); }

  replyScript(script: EndedScript, options?: ReplyOptions): Promise<RegisteredStub> {
    return this.answer("stream",
      { ...options, chunkDelayMs: script.chunkDelayMs, steps: script.steps(), ...this.framingFields() });
  }

  replyLive(options?: ReplyOptions): Promise<RegisteredStub> {
    return this.answer("live", { ...options, ...this.framingFields() });
  }

  private framingFields() {
    return this.frame !== "sse" ? { framing: this.frame } : {};
  }
}

interface StreamCommandSender {
  sendStreamCommand(id: string, action: string, data?: JsonValue, event?: string): Promise<void>;
}

/** An open connection held by a {@link StreamStub.replyLive} stub. */
export class LiveStream {
  readonly id: string;
  #sender: StreamCommandSender;

  constructor(sender: StreamCommandSender, id: string) {
    this.#sender = sender;
    this.id = id;
  }

  async send(data: JsonValue, { event }: { event?: string } = {}): Promise<this> {
    await this.#sender.sendStreamCommand(this.id, "send", data, event);
    return this;
  }

  async error(message: string): Promise<this> {
    await this.#sender.sendStreamCommand(this.id, "error", message);
    return this;
  }

  close(): Promise<void> { return this.#sender.sendStreamCommand(this.id, "close"); }
  abort(): Promise<void> { return this.#sender.sendStreamCommand(this.id, "abort"); }
}
