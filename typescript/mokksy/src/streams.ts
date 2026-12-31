import type { JsonValue } from "./journal.ts";
import { Stub, type RegisteredStub, type StubRegistry } from "./stub.ts";

type Framing = "sse" | "ndjson" | "raw";
type DelayOptions = { delay?: number };
type ChunkOptions = DelayOptions & { event?: string };

/**
 * Chunks, errors and an optional abort, each after its own delay in milliseconds.
 *
 * On a WebSocket a chunk is a text frame, `chunkBytes` a binary one, `close` sends the close frame and `error` is
 * rejected.
 */
export class StreamScript {
  #steps: Record<string, unknown>[] = [];

  chunk(data: JsonValue, { delay = 0, event }: ChunkOptions = {}): this {
    return this.#step({ action: "chunk", data }, delay, event);
  }

  error(message: string, { delay = 0 }: DelayOptions = {}): this {
    return this.#step({ action: "error", data: message }, delay);
  }

  abort({ delay = 0 }: DelayOptions = {}): this {
    return this.#step({ action: "abort" }, delay);
  }

  /** Sends `data` as it is; a binary frame on a WebSocket. */
  chunkBytes(data: Uint8Array, { delay = 0 }: DelayOptions = {}): this {
    return this.#step({ action: "chunk", dataBase64: Buffer.from(data).toString("base64") }, delay);
  }

  /** Closes a WebSocket, with an optional code and reason; later steps are never sent. HTTP streams reject it. */
  close({ code, reason, delay = 0 }: DelayOptions & { code?: number; reason?: string } = {}): this {
    return this.#step({ action: "close", code, reason }, delay);
  }

  steps(): object[] { return this.#steps.map((step) => ({ ...step })); }

  #step(step: Record<string, unknown>, delay: number, event?: string): this {
    if (!Number.isFinite(delay)) throw new RangeError("delay must be finite");
    if (delay !== 0) step.delayMs = delay;
    if (event !== undefined) step.event = event;
    this.#steps.push(step);
    return this;
  }
}

/** A streaming POST stub: a scripted stream or a live one driven from the test. */
export class StreamStub extends Stub {
  private readonly frame: Framing = "sse";

  constructor(registry: StubRegistry, path: string) {
    super(registry, path);
  }

  framing(framing: Framing): this { return this.copy({ frame: framing }); }

  replyScript(script: StreamScript): Promise<RegisteredStub> {
    return this.reply("stream", { steps: script.steps(), ...this.framingFields() });
  }

  replyLive(): Promise<RegisteredStub> { return this.reply("live", this.framingFields()); }

  private framingFields(): Record<string, unknown> {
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

  async chunk(data: JsonValue, event?: string): Promise<this> {
    await this.#sender.sendStreamCommand(this.id, "chunk", data, event);
    return this;
  }

  async error(message: string): Promise<this> {
    await this.#sender.sendStreamCommand(this.id, "error", message);
    return this;
  }

  close(): Promise<void> { return this.#sender.sendStreamCommand(this.id, "close"); }
  abort(): Promise<void> { return this.#sender.sendStreamCommand(this.id, "abort"); }
}
