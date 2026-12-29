package dev.mokksy.client;

import com.google.gson.JsonObject;

/** A WebSocket message, {@code received} or {@code sent}, or a {@code chunk} of a streamed reply. */
public final class MessageEvent extends Event {
  MessageEvent(JsonObject wire) {
    super(wire);
  }

  /** The headers and query of the WebSocket handshake; {@code null} for a {@code chunk}. */
  public RecordedRequest handshake() {
    return type().equals("chunk") ? null : data;
  }
}
