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
 */
public final class EventQuery {
  private final String type;
  private final String path;
  private final String stubId;
  private final String stream;
  private final long afterSeq;
  private final List<String> matchers;
  private final List<Predicate<Event>> conditions;

  private EventQuery(String type, String path, String stubId, String stream, long afterSeq, List<String> matchers,
      List<Predicate<Event>> conditions) {
    this.type = type;
    this.path = path;
    this.stubId = stubId;
    this.stream = stream;
    this.afterSeq = afterSeq;
    this.matchers = matchers;
    this.conditions = conditions;
  }

  /** Every event. */
  public static EventQuery any() {
    return new EventQuery(null, null, null, null, 0, List.of(), List.of());
  }

  /** Requests on exactly this path, without the scope prefix. */
  public static EventQuery request(String path) {
    return new EventQuery("request", path, null, null, 0, List.of(), List.of());
  }

  /** Messages received on the WebSocket {@code stream}, after the event {@code afterSeq}. */
  static EventQuery received(String stream, long afterSeq) {
    return new EventQuery("received", null, null, stream, afterSeq, List.of(), List.of());
  }

  /** Only events served by this stub. */
  public EventQuery stub(RegisteredStub stub) {
    return new EventQuery(type, path, stub.id(), stream, afterSeq, matchers, conditions);
  }

  /** Only events recorded after this one. */
  public EventQuery after(Event event) {
    return new EventQuery(type, path, stubId, stream, event.seq(), matchers, conditions);
  }

  /** Requires the body value at {@code jsonPath} to equal the given JSON literal, as on a stub. */
  public EventQuery matchEquals(String jsonPath, String jsonLiteral) {
    return match(Json.matcher(jsonPath, "equals", jsonLiteral));
  }

  /** Requires the (stringified) body value at {@code jsonPath} to contain {@code text}. */
  public EventQuery matchContains(String jsonPath, String text) {
    return match(Json.matcher(jsonPath, "contains", Json.str(text)));
  }

  /** Requires the body number at {@code jsonPath} to be within 1e-6 of {@code value}. */
  public EventQuery matchNear(String jsonPath, double value) {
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
  public EventQuery where(Predicate<Event> condition) {
    var all = new ArrayList<>(conditions);
    all.add(condition);
    return new EventQuery(type, path, stubId, stream, afterSeq, matchers, List.copyOf(all));
  }

  private EventQuery match(String matcher) {
    var all = new ArrayList<>(matchers);
    all.add(matcher);
    return new EventQuery(type, path, stubId, stream, afterSeq, List.copyOf(all), conditions);
  }

  long afterSeq() {
    return afterSeq;
  }

  List<Event> filter(List<Event> events) {
    return events.stream().filter(event -> conditions.stream().allMatch(c -> c.test(event))).toList();
  }

  /** The request body of the query endpoint; {@code limit} 0 means no limit. */
  String toJson(long after, int limit) {
    var json = new StringBuilder("{\"afterSeq\":").append(after);
    if (limit > 0 && conditions.isEmpty()) json.append(",\"limit\":").append(limit);
    if (type != null) json.append(",\"type\":").append(Json.str(type));
    if (path != null) json.append(",\"path\":").append(Json.str(path));
    if (stubId != null) json.append(",\"stub\":").append(Json.str(stubId));
    if (stream != null) json.append(",\"stream\":").append(Json.str(stream));
    if (!matchers.isEmpty()) json.append(",\"match\":[").append(String.join(",", matchers)).append(']');
    return json.append('}').toString();
  }

  @Override
  public String toString() {
    return (stream != null ? "message received on " + stream : path == null ? "any event" : "request " + path)
        + (stubId == null ? "" : " served by " + stubId)
        + (afterSeq == 0 ? "" : " after #" + afterSeq)
        + (matchers.isEmpty() ? "" : " matching " + String.join(", ", matchers))
        + (conditions.isEmpty() ? "" : " with a custom condition");
  }
}
