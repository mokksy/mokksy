package dev.mokksy.client;

import com.google.gson.JsonObject;

/** A WebSocket {@code open} or {@code close}, or the {@code close} of a streamed reply. */
public final class ConnectionEvent extends Event {
  ConnectionEvent(JsonObject wire) {
    super(wire);
  }

  /** The headers and query of the WebSocket handshake; {@code null} for the end of a streamed reply. */
  public RecordedRequest handshake() {
    return data.headers().isEmpty() ? null : data;
  }
}
