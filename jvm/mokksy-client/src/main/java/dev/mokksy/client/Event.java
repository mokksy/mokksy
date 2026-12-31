package dev.mokksy.client;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.util.ArrayList;
import java.util.List;

/**
 * One entry of the server's journal, as returned by {@link MokksyClient#events(EventQuery)}. A typed query, such as
 * {@link EventQuery#response()}, returns the matching subtype. An accessor that does not apply to an event gives
 * {@code null}; a type this client does not know is a plain {@code Event}.
 *
 * <pre>{@code
 * var response = mokksy.awaitEvent(EventQuery.response().path("/payments"), Duration.ofSeconds(5));
 * response.status(); // 201
 * }</pre>
 */
public sealed class Event permits RequestEvent, ResponseEvent, WebhookReplyEvent, MessageEvent, ConnectionEvent {
  private final long seq;
  private final long exchange;
  private final String type;
  private final JsonObject wire;
  final RecordedRequest data;

  Event(JsonObject wire) {
    this.seq = wire.get("seq").getAsLong();
    this.exchange = wire.get("exchange").getAsLong();
    this.type = wire.get("type").getAsString();
    this.wire = wire;
    this.data = new RecordedRequest(wire);
  }

  static List<Event> listOf(String journalJson) {
    var events = new ArrayList<Event>();
    JsonParser.parseString(journalJson).getAsJsonArray().forEach(element -> events.add(of(element.getAsJsonObject())));
    return List.copyOf(events);
  }

  private static Event of(JsonObject wire) {
    return switch (wire.get("type").getAsString()) {
      case "request", "webhook" -> new RequestEvent(wire);
      case "response" -> new ResponseEvent(wire);
      case "webhookReply" -> new WebhookReplyEvent(wire);
      case "received", "sent", "chunk" -> new MessageEvent(wire);
      case "open", "close" -> new ConnectionEvent(wire);
      default -> new Event(wire);
    };
  }

  /** Position in the journal; grows in the order events are recorded. */
  public long seq() {
    return seq;
  }

  /**
   * The {@link #seq()} of the {@code request} or {@code webhook} that began the exchange; WebSocket events carry that
   * of their handshake.
   */
  public long exchange() {
    return exchange;
  }

  /**
   * What happened: {@code request}, {@code response}, {@code chunk}, {@code open}, {@code received}, {@code sent},
   * {@code close}, {@code webhook} or {@code webhookReply}.
   *
   * <p>A WebSocket {@code sent} is recorded once the write succeeds, so a client may get the message just before the
   * event is visible, and the {@code received} event of its answer may come first: await {@code sent}, do not query once.
   */
  public String type() {
    return type;
  }

  /** The method of the request that the event belongs to. */
  public String method() {
    return data.method();
  }

  /** The path of the request that the event belongs to, without the scope prefix. */
  public String path() {
    return data.path();
  }

  /** As {@link RecordedRequest#scope()}. */
  public String scope() {
    return data.scope();
  }

  /** As {@link RecordedRequest#matchedStub()}. */
  public String matchedStub() {
    return data.matchedStub();
  }

  /** When the event was recorded, in milliseconds since the Unix epoch. */
  public long timestampMs() {
    return data.timestampMs();
  }

  /** Id of the WebSocket or streamed reply. */
  public String stream() {
    return string("stream");
  }

  /** The request of a {@code request}, {@code webhook} or {@code webhookReply}. */
  public RecordedRequest request() {
    return null;
  }

  /** The status of a {@code response} or {@code webhookReply}. */
  public Integer status() {
    var status = wire.get("status");
    return status == null || status.isJsonNull() ? null : status.getAsInt();
  }

  /** Why a webhook got no status. */
  public String error() {
    return string("error");
  }

  /** As {@link RecordedRequest#binary()}. */
  public Boolean binary() {
    return data.binary();
  }

  /** The close code of a {@code close}. */
  public Integer code() {
    var code = wire.get("code");
    return code == null || code.isJsonNull() ? null : code.getAsInt();
  }

  /** The close reason of a {@code close}. */
  public String reason() {
    return string("reason");
  }

  /** On a {@code close}, whether the connection or stream ended without completing. */
  public Boolean aborted() {
    var aborted = wire.get("aborted");
    return aborted == null || aborted.isJsonNull() ? null : aborted.getAsBoolean();
  }

  /** The SSE event name of a {@code chunk}. */
  public String eventName() {
    return string("event");
  }

  /** Why a body was not kept: {@code notRecorded} or {@code tooLarge}. */
  public String bodyDropped() {
    return string("bodyDropped");
  }

  /** The body of the request, message, reply or chunk, as {@link RecordedRequest#body()}. */
  public String body() {
    return data.body();
  }

  /** As {@link RecordedRequest#bodyBytes()}. */
  public byte[] bodyBytes() {
    return data.bodyBytes();
  }

  /** As {@link RecordedRequest#body(Class)}. */
  public <T> T body(Class<T> type) {
    return data.body(type);
  }

  /** As {@link RecordedRequest#body(String)}. */
  public String body(String pointer) {
    return data.body(pointer);
  }

  /** As {@link RecordedRequest#body(String, Class)}. */
  public <T> T body(String pointer, Class<T> type) {
    return data.body(pointer, type);
  }

  private String string(String key) {
    var value = wire.get(key);
    return value == null || value.isJsonNull() ? null : value.getAsString();
  }

  @Override
  public String toString() {
    var status = status();
    var stream = stream();
    return "#" + seq + " " + type + " " + data + (status == null ? "" : " " + status)
        + " exchange=#" + exchange + (stream == null ? "" : " stream=" + stream);
  }
}
