package dev.mokksy.client;

import java.util.List;

/**
 * A stub on the server, returned by every {@code reply*} method, {@link MokksyServer#register(String)} and
 * {@link MokksyServer#agentCard(String)}.
 *
 * <pre>{@code
 * var weather = mokksy.openai().chat().userMessageContains("weather").replyText("Sunny");
 * // ... run the code under test
 * weather.verify(1);
 * assertThat(weather.requests().get(0).body("/messages/0/content")).contains("Tallinn");
 * }</pre>
 */
public final class RegisteredStub {
  private final MokksyServer server;
  private final String id;
  private final String name;

  RegisteredStub(MokksyServer server, String id, String name) {
    this.server = server;
    this.id = id;
    this.name = name;
  }

  public String id() {
    return id;
  }

  /** How many requests this stub has served since the request log was last cleared. */
  public int matchCount() {
    return Integer.parseInt(server.requestsOf(id).headers().firstValue("x-mokksy-count").orElseThrow());
  }

  /**
   * The requests this stub served that the journal still holds, oldest first.
   *
   * @throws IllegalStateException if the server refuses
   */
  public List<RecordedRequest> requests() {
    return RecordedRequest.listOf(server.requestsOf(id).body());
  }

  /**
   * Checks that this stub served exactly {@code times} requests since the request log was last cleared, including
   * the match of a consumed {@code once()} stub.
   *
   * <pre>{@code
   * stub.verify(1);
   * }</pre>
   *
   * @throws IllegalArgumentException if {@code times} is negative
   * @throws AssertionError with the expected and actual counts and the unmatched requests that came closest to this
   *     stub
   */
  public void verify(int times) {
    if (times < 0) throw new IllegalArgumentException("times must be non-negative, got " + times);
    var actual = matchCount();
    if (actual == times) return;
    var r = server.nearMisses(id);
    var misses = RecordedRequest.describeMisses(RecordedRequest.listOf(r.body()));
    var near = (misses.isEmpty()
        ? "no unmatched request came close to this stub"
        : "Unmatched requests that came closest:\n" + misses) + MokksyServer.droppedNote(r);
    var who = name == null ? id : id + " (" + name + ")";
    throw new AssertionError("Stub " + who + " served " + actual + " request(s), expected " + times + "; " + near);
  }

  /** Removes the stub; {@code false} if it is already gone, for example a consumed {@code once()} stub. */
  public boolean remove() {
    return server.removeStub(id);
  }
}
