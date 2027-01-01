import { DEFAULT_AWAIT, EventQuery, type MessageEvent } from "./events.ts";
import { PlainStub } from "./http.ts";
import type { JsonValue, RecordedRequest } from "./journal.ts";
import { defined, type ReplyOptions } from "./reply.ts";
import type { EndedScript } from "./streams.ts";
import { Stub, type LiveAdmin, type LiveStub, type RegisteredStub, type Route, type StubRegistry } from "./stub.ts";

/** What answers once a WebSocket is open. */
export type WebSocketOpen = {
  /** The connection stays open unless the script closes or aborts it; an empty script sends nothing. */
  reply(script: EndedScript, options?: ReplyOptions): Promise<LiveStub<WebSocketConnection>>;
};

/**
 * A WebSocket endpoint: the matchers select the handshake, `replyError` refuses it. Messaging is experimental in 1.0.
 *
 * ```ts
 * await mokksy.webSocket("/realtime").onOpen().reply(new StreamScript().send({ type: "session.created" }));
 * await mokksy.webSocket("/realtime").onMessage().body("/type", "ping").reply(new StreamScript().send({ type: "pong" }));
 * ```
 *
 * @experimental
 */
export class WebSocketStub extends PlainStub {
  private readonly replyHeaders: Readonly<Record<string, string>> = {};

  constructor(registry: StubRegistry, path: string) {
    super(registry, path, "GET");
  }

  /** What to play once the connection is open. */
  onOpen(): WebSocketOpen {
    return {
      reply: async (script, options) => {
        const stub = await this.answer("websocket",
          { ...options, chunkDelayMs: script.chunkDelayMs, open: script.steps() });
        return this.registry.live(stub, (admin, id) => new WebSocketConnection(admin, id));
      },
    };
  }

  /** Answers the messages of connections whose handshake meets the matchers set so far; then match the message. */
  onMessage(): WebSocketMessageStub {
    return this.copy({}, WebSocketMessageStub.prototype) as Stub as WebSocketMessageStub;
  }

  /**
   * Adds a header to the handshake response, such as the subprotocol the client asked for. A message has no handshake
   * to answer, so `onMessage` is gone from the result.
   */
  replyHeader(name: string, value: string): this & { readonly onMessage: never } {
    return this.copy({ replyHeaders: { ...this.replyHeaders, [name]: value } }) as this & { readonly onMessage: never };
  }

  protected override answer(kind: string, fields: object = {}, route?: Route): Promise<RegisteredStub> {
    const headers = { ...this.replyHeaders, ...(fields as { headers?: object }).headers };
    return super.answer(kind, defined({ ...fields, headers: Object.keys(headers).length > 0 ? headers : undefined }), route);
  }
}

/**
 * Answers WebSocket messages, from `webSocket(path).onMessage()`: the matchers see the handshake's path and headers,
 * with the message as body.
 *
 * @experimental
 */
export class WebSocketMessageStub extends Stub {
  reply(script: EndedScript, options?: ReplyOptions): Promise<RegisteredStub> {
    return this.answer("websocketMessage", { ...options, chunkDelayMs: script.chunkDelayMs, steps: script.steps() });
  }
}

/**
 * One open WebSocket of the server, returned by {@link LiveStub.awaitConnection}. Every method acts on this connection only and
 * rejects when the server does, such as after it closed.
 *
 * ```ts
 * const realtime = await mokksy.webSocket("/realtime").onOpen().reply(new StreamScript());
 * const connection = await realtime.awaitConnection(5_000);
 * (await connection.awaitMessage()).body("/type");
 * await connection.send({ type: "done" });
 * await connection.close(1000, "bye");
 * ```
 */
export class WebSocketConnection {
  readonly id: string;
  #admin: LiveAdmin;
  #lastMessage = 0;

  /** Built by {@link LiveStub.awaitConnection}. */
  constructor(admin: LiveAdmin, id: string) {
    this.#admin = admin;
    this.id = id;
  }

  /** Sends a text frame; anything but a string goes as compact JSON. */
  send(data: JsonValue): Promise<this> { return this.#command({ action: "send", data }); }

  /** Sends a binary frame. */
  sendBytes(data: Uint8Array): Promise<this> {
    return this.#command({ action: "send", dataBase64: Buffer.from(data).toString("base64") });
  }

  /** Sends a close frame, with an optional code and reason. */
  async close(code?: number, reason?: string): Promise<void> {
    await this.#command({ action: "close", code, reason });
  }

  /** Drops the connection without a close frame. */
  async abort(): Promise<void> {
    await this.#command({ action: "abort" });
  }

  /** Returns the next message with the handshake metadata, sharing the cursor with {@link awaitMessageEvent}. */
  async awaitMessage(timeout = DEFAULT_AWAIT): Promise<RecordedRequest> {
    const { handshake } = await this.awaitMessageEvent(timeout);
    if (handshake === null) {
      throw new Error(`The server returned a message without a WebSocket handshake for ${this.id}`);
    }
    return handshake;
  }

  /**
   * The next message the client sent on this connection that this method has not returned yet, waiting up to
   * `timeout` milliseconds for it. Read a binary one with `bodyBytes()`. Messages the journal dropped to keep within
   * its limits are skipped. Throws an `AssertionError` listing the latest events when the timeout passes.
   * Make one call at a time on a connection: overlapping calls return the same message.
   */
  async awaitMessageEvent(timeout = DEFAULT_AWAIT): Promise<MessageEvent> {
    const event = await this.#admin.awaitEvent(EventQuery.messageReceived().stream(this.id).afterPosition(this.#lastMessage), timeout);
    this.#lastMessage = event.seq;
    return event;
  }

  async #command(command: object): Promise<this> {
    await this.#admin.streamCommand(this.id, command);
    return this;
  }
}
