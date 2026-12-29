package dev.mokksy.client;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Predicate;

/**
 * Which events of the journal to look at; every condition must hold. Queries are immutable.
 *
 * <pre>{@code
 * var paid = EventQuery.request("/payments").matchEquals("/status", "\"paid\"");
 * mokksy.awaitEvent(paid, Duration.ofSeconds(5));
 * }</pre>
 *
 * @param <E> the events the query returns
 */
public final class EventQuery<E extends Event> {
  private final Class<E> eventClass;
  private final String type;
  private String path;
  private String stubId;
  private String stream;
  private Long exchange;
  private Integer status;
  private long afterSeq;
  private List<String> matchers = List.of();
  private List<Predicate<? super E>> conditions = List.of();

  private EventQuery(Class<E> eventClass, String type) {
    this.eventClass = eventClass;
    this.type = type;
  }

  /** Every event. */
  public static EventQuery<Event> any() {
    return new EventQuery<>(Event.class, null);
  }

  /** Requests on exactly this path, without the scope prefix. */
  public static EventQuery<RequestEvent> request(String path) {
    return new EventQuery<>(RequestEvent.class, "request").path(path);
  }

  /** Replies of the server. */
  public static EventQuery<ResponseEvent> response() {
    return new EventQuery<>(ResponseEvent.class, "response");
  }

  /** WebSocket messages from the client. */
  public static EventQuery<MessageEvent> messageReceived() {
    return new EventQuery<>(MessageEvent.class, "received");
  }

  /** WebSocket messages from the server. */
  public static EventQuery<MessageEvent> messageSent() {
    return new EventQuery<>(MessageEvent.class, "sent");
  }

  /** Frames of streamed replies; recorded only when the stub or server records responses. */
  public static EventQuery<MessageEvent> streamChunk() {
    return new EventQuery<>(MessageEvent.class, "chunk");
  }

  /** Opened WebSockets. */
  public static EventQuery<ConnectionEvent> connectionOpened() {
    return new EventQuery<>(ConnectionEvent.class, "open");
  }

  /** Closed WebSockets and ended streamed replies. */
  public static EventQuery<ConnectionEvent> connectionClosed() {
    return new EventQuery<>(ConnectionEvent.class, "close");
  }

  /** Webhooks the server sends. */
  public static EventQuery<RequestEvent> webhook() {
    return new EventQuery<>(RequestEvent.class, "webhook");
  }

  /** What webhooks got back. */
  public static EventQuery<WebhookReplyEvent> webhookReply() {
    return new EventQuery<>(WebhookReplyEvent.class, "webhookReply");
  }

  /** Only events on exactly this path, without the scope prefix. */
  public EventQuery<E> path(String path) {
    var query = copy();
    query.path = path;
    return query;
  }

  /** Only events served or sent by this stub. */
  public EventQuery<E> stub(RegisteredStub stub) {
    var query = copy();
    query.stubId = stub.id();
    return query;
  }

  /** Only events of the WebSocket or streamed reply with this {@link Event#stream()} id. */
  public EventQuery<E> stream(String id) {
    var query = copy();
    query.stream = id;
    return query;
  }

  /** Only events of the same exchange as this one, such as the response to a request. */
  public EventQuery<E> exchange(Event event) {
    var query = copy();
    query.exchange = event.exchange();
    return query;
  }

  /** Only replies with this status; for {@link #response()} and {@link #webhookReply()}. */
  public EventQuery<E> status(int status) {
    var query = copy();
    query.status = status;
    return query;
  }

  /** Only events recorded after this one. */
  public EventQuery<E> after(Event event) {
    return after(event.seq());
  }

  EventQuery<E> after(long seq) {
    var query = copy();
    query.afterSeq = seq;
    return query;
  }

  /** Requires the body value at {@code jsonPath} to equal the given JSON literal, as on a stub. */
  public EventQuery<E> matchEquals(String jsonPath, String jsonLiteral) {
    return match(Json.matcher(jsonPath, "equals", jsonLiteral));
  }

  /** Requires the (stringified) body value at {@code jsonPath} to contain {@code text}. */
  public EventQuery<E> matchContains(String jsonPath, String text) {
    return match(Json.matcher(jsonPath, "contains", Json.str(text)));
  }

  /** Requires the body number at {@code jsonPath} to be within 1e-6 of {@code value}. */
  public EventQuery<E> matchNear(String jsonPath, double value) {
    return match(Json.matcher(jsonPath, "near", Double.toString(value)));
  }

  /**
   * Requires the event to pass {@code condition}, for what the matchers cannot express. It runs in the test process,
   * so the server sends every event that meets the other conditions.
   *
   * <pre>{@code
   * EventQuery.request("/payments").where(e -> e.request().headers().containsKey("idempotency-key"));
   * }</pre>
   */
  public EventQuery<E> where(Predicate<? super E> condition) {
    var query = copy();
    var all = new ArrayList<>(conditions);
    all.add(condition);
    query.conditions = List.copyOf(all);
    return query;
  }

  private EventQuery<E> match(String matcher) {
    var query = copy();
    var all = new ArrayList<>(matchers);
    all.add(matcher);
    query.matchers = List.copyOf(all);
    return query;
  }

  private EventQuery<E> copy() {
    var query = new EventQuery<>(eventClass, type);
    query.path = path;
    query.stubId = stubId;
    query.stream = stream;
    query.exchange = exchange;
    query.status = status;
    query.afterSeq = afterSeq;
    query.matchers = matchers;
    query.conditions = conditions;
    return query;
  }

  long afterSeq() {
    return afterSeq;
  }

  List<E> filter(List<Event> events) {
    return events.stream().map(eventClass::cast).filter(event -> conditions.stream().allMatch(c -> c.test(event)))
        .toList();
  }

  /** The request body of the query endpoint; {@code limit} 0 means no limit. */
  String toJson(long after, int limit) {
    var json = new StringBuilder("{\"afterSeq\":").append(after);
    if (limit > 0 && conditions.isEmpty()) json.append(",\"limit\":").append(limit);
    if (type != null) json.append(",\"type\":").append(Json.str(type));
    if (path != null) json.append(",\"path\":").append(Json.str(path));
    if (stubId != null) json.append(",\"stub\":").append(Json.str(stubId));
    if (stream != null) json.append(",\"stream\":").append(Json.str(stream));
    if (exchange != null) json.append(",\"exchange\":").append(exchange);
    if (status != null) json.append(",\"status\":").append(status);
    if (!matchers.isEmpty()) json.append(",\"match\":[").append(String.join(",", matchers)).append(']');
    return json.append('}').toString();
  }

  @Override
  public String toString() {
    return (type == null ? "any event" : type)
        + (path == null ? "" : " " + path)
        + (stream == null ? "" : " on " + stream)
        + (exchange == null ? "" : " of exchange #" + exchange)
        + (status == null ? "" : " with status " + status)
        + (stubId == null ? "" : " served by " + stubId)
        + (afterSeq == 0 ? "" : " after #" + afterSeq)
        + (matchers.isEmpty() ? "" : " matching " + String.join(", ", matchers))
        + (conditions.isEmpty() ? "" : " with a custom condition");
  }
}
