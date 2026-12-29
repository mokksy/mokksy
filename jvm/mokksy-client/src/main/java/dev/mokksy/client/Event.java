package dev.mokksy.client;

import com.google.gson.JsonParser;
import java.util.ArrayList;
import java.util.List;

/**
 * One entry of the server's journal, as returned by {@link MokksyServer#events(EventQuery)}.
 *
 * <pre>{@code
 * var event = mokksy.awaitEvent(EventQuery.request("/payments"), Duration.ofSeconds(5));
 * event.request().body("/amount");
 * }</pre>
 */
public final class Event {
  private final long seq;
  private final String type;
  private final RecordedRequest request;

  private Event(long seq, String type, RecordedRequest request) {
    this.seq = seq;
    this.type = type;
    this.request = request;
  }

  static List<Event> listOf(String journalJson) {
    var events = new ArrayList<Event>();
    JsonParser.parseString(journalJson).getAsJsonArray().forEach(element -> {
      var wire = element.getAsJsonObject();
      events.add(new Event(wire.get("seq").getAsLong(), wire.get("type").getAsString(), new RecordedRequest(wire)));
    });
    return List.copyOf(events);
  }

  /** Position in the journal; grows in the order events are recorded. */
  public long seq() {
    return seq;
  }

  /**
   * What happened; {@code request} for a received request.
   *
   * <p>A WebSocket {@code sent} is recorded once the write succeeds, so a client may get the message just before the
   * event is visible, and the {@code received} event of its answer may come first: await {@code sent}, do not query once.
   */
  public String type() {
    return type;
  }

  /** As {@link RecordedRequest#binary()}. */
  public Boolean binary() {
    return request.binary();
  }

  /** The request of the event. */
  public RecordedRequest request() {
    return request;
  }

  @Override
  public String toString() {
    return "#" + seq + " " + type + " " + request;
  }
}
