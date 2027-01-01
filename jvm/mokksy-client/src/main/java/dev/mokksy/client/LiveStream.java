package dev.mokksy.client;

import com.google.gson.JsonObject;

/** An open connection held by a live stub; what is sent here goes straight to the client. */
public sealed class LiveStream permits LiveSse {
  private final MokksyClient server;
  private final String id;

  LiveStream(MokksyClient server, String id) {
    this.server = server;
    this.id = id;
  }

  public String id() {
    return id;
  }

  /** Sends a text or JSON value to the open stream. */
  public LiveStream send(Object data) {
    return command(Steps.action("send", data));
  }

  /** Writes {@code data} without the framing, to break the protocol. */
  public LiveStream sendRaw(String data) {
    return command(Steps.action("raw", (Object) data));
  }

  /** As {@link #sendRaw(String)}, with any bytes. */
  public LiveStream sendRaw(byte[] data) {
    return command(Steps.action("raw", data));
  }

  /** Sends an error message (an SSE {@code error} event on SSE) and keeps the stream open. */
  public LiveStream error(String message) {
    return command(Steps.action("error", (Object) message));
  }

  /** Ends the response body cleanly. */
  public void close() {
    command(Steps.action("close"));
  }

  /** Drops the connection mid-body. */
  public void abort() {
    command(Steps.action("abort"));
  }

  final LiveStream command(JsonObject command) {
    server.streamCommand(id, Json.GSON.toJson(command));
    return this;
  }
}
