import { DEFAULT_AWAIT, EventQuery, type Event, type MessageEvent } from "./events.ts";
import type { JsonValue, RecordedRequest } from "./journal.ts";
import type { StreamScript } from "./streams.ts";
import { Stub, type Fields, type RegisteredStub, type StubRegistry } from "./stub.ts";

/**
 * A WebSocket endpoint: the matchers select the handshake, `replyError` refuses it.
 *
 * ```ts
 * await mokksy.webSocket("/realtime")
 *   .onOpen(new StreamScript().chunk({ type: "session.created" }))
 *   .replyWebSocket();
 * ```
 */
export class WebSocketStub extends Stub {
  private readonly openSteps: readonly object[] = [];
  private readonly replyHeaders: Readonly<Record<string, string>> = {};

  constructor(registry: StubRegistry, path: string) {
    super(registry, path, "GET");
  }

  /** What to play once the connection is open; it then stays open unless the script closes or aborts it. */
  onOpen(script: StreamScript): this { return this.copy({ openSteps: script.steps() }); }

  /** Adds a header to the handshake response, such as the subprotocol the client asked for. */
  replyHeader(name: string, value: string): this { return this.copy({ replyHeaders: { ...this.replyHeaders, [name]: value } }); }

  replyWebSocket(): Promise<RegisteredStub> { return this.reply("websocket", { open: this.openSteps }); }

  protected override reply(kind: string, fields: Fields, pathSuffix?: string, extraMatch?: object[], priority?: number) {
    const headers = Object.keys(this.replyHeaders).length > 0 ? { headers: this.replyHeaders } : {};
    return super.reply(kind, { ...fields, ...headers }, pathSuffix, extraMatch, priority);
  }
}

/**
 * Answers WebSocket messages: the matchers see the handshake's path and headers, with the message as body.
 *
 * ```ts
 * await mokksy.webSocketMessage("/realtime")
 *   .matchEquals("/type", "ping")
 *   .replyMessages(new StreamScript().chunk({ type: "pong" }));
 * ```
 */
export class WebSocketMessageStub extends Stub {
  constructor(registry: StubRegistry, path: string) {
    super(registry, path, "GET");
  }

  replyMessages(script: StreamScript): Promise<RegisteredStub> {
    return this.reply("websocketMessage", { steps: script.steps() });
  }

  /** A message has no HTTP response: script a `close` with a code instead. Always rejects. */
  override async replyError(_status: number, _body: string, _contentType?: string): Promise<never> {
    throw new Error("A WebSocket message has no HTTP response; script a close instead");
  }
}

interface WebSocketAdmin {
  streamCommand(id: string, command: object): Promise<void>;
  awaitEvent<E extends Event>(query: EventQuery<E>, timeout: number): Promise<E>;
}

/**
 * One open WebSocket of the server, returned by `awaitWebSocket`. Every method acts on this connection only and
 * rejects when the server does, such as after it closed.
 *
 * ```ts
 * const connection = await mokksy.awaitWebSocket("/realtime", 5_000);
 * (await connection.awaitMessage()).body("/type");
 * await connection.send({ type: "done" });
 * await connection.close(1000, "bye");
 * ```
 */
export class WebSocketConnection {
  readonly id: string;
  #admin: WebSocketAdmin;
  #lastMessage = 0;

  /** @internal Built by {@link MokksyClient.awaitWebSocket}. */
  constructor(admin: WebSocketAdmin, id: string) {
    this.#admin = admin;
    this.id = id;
  }

  /** Sends a text frame; anything but a string goes as compact JSON. */
  send(data: JsonValue): Promise<this> { return this.#command({ action: "chunk", data }); }

  /** Sends a binary frame. */
  sendBytes(data: Uint8Array): Promise<this> {
    return this.#command({ action: "chunk", dataBase64: Buffer.from(data).toString("base64") });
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
