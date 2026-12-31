package dev.mokksy.client;

/** An open connection held by a {@link StreamStub#replyLive} stub; chunks pushed here go straight to the client. */
public final class LiveStream {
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
    return send(data, null);
  }

  /** Sends a value with an optional SSE event name. */
  public LiveStream send(Object data, String event) {
    return command("send", Json.GSON.toJson(data), event);
  }

  /** Sends an error frame (SSE {@code event: error}) and keeps the stream open. */
  public LiveStream error(String message) {
    return command("error", Json.str(message), null);
  }

  /** Ends the response body cleanly. */
  public void close() {
    command("close", null, null);
  }

  /** Drops the connection mid-body. */
  public void abort() {
    command("abort", null, null);
  }

  private LiveStream command(String action, String dataJson, String event) {
    server.streamCommand(id, "{\"action\":\"" + action + "\""
        + (dataJson == null ? "" : ",\"data\":" + dataJson)
        + (event == null ? "" : ",\"event\":" + Json.str(event)) + "}");
    return this;
  }
}
