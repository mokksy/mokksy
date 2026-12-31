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
  private String open = "[]";
  private Duration chunkDelay = Duration.ZERO;

  WebSocketStub(MokksyServer server, String path) {
    super(server, "GET", path);
  }

  /** What to play once the connection is open; it then stays open unless the script closes or aborts it. */
  public WebSocketStub onOpen(StreamScript script) {
    var next = copy();
    next.open = script.stepsJson();
    return next;
  }

  /**
   * Adds a header to the handshake response, such as the subprotocol the client asked for.
   *
   * <pre>{@code
   * mokksy.webSocket("/realtime").replyHeader("Sec-WebSocket-Protocol", "realtime").replyWebSocket();
   * }</pre>
   */
  public WebSocketStub replyHeader(String name, String value) {
    return withReplyHeader(name, value);
  }

  /** Waits this long between the {@code open} steps. */
  public WebSocketStub delayBetweenChunks(Duration delay) {
    var next = copy();
    next.chunkDelay = delay;
    return next;
  }

  public RegisteredStub replyWebSocket() {
    return send("websocket", "\"open\":" + open + chunkDelayField(chunkDelay)
        + headersField(replyHeaders));
  }
}
