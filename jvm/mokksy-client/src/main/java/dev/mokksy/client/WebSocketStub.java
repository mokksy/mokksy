package dev.mokksy.client;

import java.time.Duration;

/**
 * A WebSocket endpoint: the matchers select the handshake, {@link #replyError} refuses it.
 *
 * <pre>{@code
 * mokksy.webSocket("/realtime")
 *     .onOpen(new StreamScript().chunk("{\\"type\\":\\"session.created\\"}"))
 *     .replyWebSocket();
 * }</pre>
 */
public final class WebSocketStub extends Stub<WebSocketStub> {
  private StreamScript open = new StreamScript();
  private Duration chunkDelay = Duration.ZERO;

  WebSocketStub(MokksyServer server, String path) {
    super(server, "GET", path);
  }

  /** What to play once the connection is open; it then stays open unless the script closes or aborts it. */
  public WebSocketStub onOpen(StreamScript script) {
    this.open = script;
    return this;
  }

  /**
   * Adds a header to the handshake response, such as the subprotocol the client asked for.
   *
   * <pre>{@code
   * mokksy.webSocket("/realtime").replyHeader("Sec-WebSocket-Protocol", "realtime").replyWebSocket();
   * }</pre>
   */
  public WebSocketStub replyHeader(String name, String value) {
    replyHeaders.put(name, value);
    return this;
  }

  /** Waits this long between the {@code open} steps. */
  public WebSocketStub delayBetweenChunks(Duration delay) {
    this.chunkDelay = delay;
    return this;
  }

  public RegisteredStub replyWebSocket() {
    return send("websocket", "\"open\":" + open.stepsJson() + chunkDelayField(chunkDelay)
        + headersField(replyHeaders));
  }
}
