package dev.mokksy.client;

import java.time.Duration;
import java.util.Base64;

/**
 * One open WebSocket of the server, returned by {@link LiveStub#awaitConnection}. Every method acts on this
 * connection only and throws {@link IllegalStateException} when the server rejects it, such as after it closed.
 *
 * <pre>{@code
 * var realtime = mokksy.webSocket("/realtime").onOpen().reply(new StreamScript());
 * var connection = realtime.awaitConnection(Duration.ofSeconds(5));
 * connection.awaitMessage().body("/type");
 * connection.send("{\\"type\\":\\"done\\"}").close(1000, "bye");
 * }</pre>
 */
public final class WebSocketConnection {
  private final MokksyClient server;
  private final String id;
  private long lastMessage;

  WebSocketConnection(MokksyClient server, String id) {
    this.server = server;
    this.id = id;
  }

  public String id() {
    return id;
  }

  /** Sends a text frame; anything but a string goes as compact JSON. */
  public WebSocketConnection send(Object data) {
    return command("\"action\":\"send\",\"data\":" + Json.GSON.toJson(data));
  }

  /** Sends a binary frame. */
  public WebSocketConnection sendBytes(byte[] data) {
    return command("\"action\":\"send\",\"dataBase64\":" + Json.str(Base64.getEncoder().encodeToString(data)));
  }

  /** Sends a close frame without a code. */
  public void close() {
    command("\"action\":\"close\"");
  }

  /** Sends a close frame with a code and reason. */
  public void close(int code, String reason) {
    command("\"action\":\"close\",\"code\":" + code + (reason == null ? "" : ",\"reason\":" + Json.str(reason)));
  }

  /** Drops the connection without a close frame. */
  public void abort() {
    command("\"action\":\"abort\"");
  }

  /** As {@link #awaitMessage(Duration)}, waiting up to 5 seconds. */
  public RecordedRequest awaitMessage() {
    return awaitMessage(MokksyClient.DEFAULT_AWAIT);
  }

  /** As {@link #awaitMessageEvent(Duration)}, waiting up to 5 seconds. */
  public MessageEvent awaitMessageEvent() {
    return awaitMessageEvent(MokksyClient.DEFAULT_AWAIT);
  }

  /** Returns the next message with the handshake metadata, using the same cursor as {@link #awaitMessageEvent}. */
  public RecordedRequest awaitMessage(Duration timeout) {
    return awaitMessageEvent(timeout).data;
  }

  /**
   * The next message the client sent on this connection that this method has not returned yet, waiting for it.
   * Its {@code body} is the message; read a binary one with {@link Event#bodyBytes()}. Messages the
   * journal dropped to keep within its limits are skipped.
   * Make one call at a time on a connection: overlapping calls return the same message.
   *
   * @throws AssertionError listing the latest events when the timeout passes
   */
  public MessageEvent awaitMessageEvent(Duration timeout) {
    var event = server.awaitEvent(EventQuery.messageReceived().stream(id).after(lastMessage), timeout);
    lastMessage = event.seq();
    return event;
  }

  private WebSocketConnection command(String members) {
    server.streamCommand(id, "{" + members + "}");
    return this;
  }
}
