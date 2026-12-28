package dev.mokksy.client;

/**
 * Answers WebSocket messages: the matchers see the handshake's path and headers, with the message as body.
 *
 * <pre>{@code
 * mokksy.webSocketMessage("/realtime")
 *     .matchEquals("/type", "\\"ping\\"")
 *     .replyMessages(new StreamScript().chunk("{\\"type\\":\\"pong\\"}"));
 * }</pre>
 */
public final class WebSocketMessageStub extends Stub<WebSocketMessageStub> {
  WebSocketMessageStub(MokksyServer server, String path) {
    super(server, "GET", path);
  }

  public RegisteredStub replyMessages(StreamScript script) {
    return send("websocketMessage", "\"steps\":" + script.stepsJson());
  }

  /**
   * A message has no HTTP response: script a {@code close} with a code instead.
   *
   * @throws UnsupportedOperationException always
   */
  @Override
  public RegisteredStub replyError(int status, String body, String contentType) {
    throw new UnsupportedOperationException("A WebSocket message has no HTTP response; script a close instead");
  }
}
