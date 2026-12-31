package dev.mokksy.client;

/** A WebSocket endpoint that sets handshake response headers. */
public final class WebSocketHandshakeStub extends HandshakeStub<WebSocketHandshakeStub> {
  WebSocketHandshakeStub(MokksyClient server, String path) {
    super(server, path);
  }
}
