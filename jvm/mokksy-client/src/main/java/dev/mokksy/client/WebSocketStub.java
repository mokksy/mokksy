package dev.mokksy.client;

/**
 * A WebSocket endpoint: the matchers select the handshake, {@code replyError} refuses it. Messaging is experimental.
 *
 * <pre>{@code
 * mokksy.webSocket("/realtime")
 *     .onOpen().reply(new StreamScript().send("{\\"type\\":\\"session.created\\"}"));
 * }</pre>
 */
public final class WebSocketStub extends HandshakeStub<WebSocketStub> {
  WebSocketStub(MokksyClient server, String path) {
    super(server, path);
  }

  /** Answers the messages of connections whose handshake meets the matchers set so far; then match the message. */
  public WebSocketMessageStub onMessage() {
    var message = new WebSocketMessageStub(server(), path());
    moveTo(message);
    return message;
  }
}
