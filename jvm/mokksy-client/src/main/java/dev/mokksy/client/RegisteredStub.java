package dev.mokksy.client;

import java.time.Duration;
import java.util.List;

/**
 * A stub on the server, returned by every {@code reply*} method, {@link MokksyClient#register(String)} and
 * {@link MokksyClient#agentCard(String)}.
 *
 * <pre>{@code
 * var weather = mokksy.openai().chat().userMessageContains("weather").replyText("Sunny");
 * // ... run the code under test
 * weather.verify(1);
 * assertThat(weather.requests().get(0).body("/messages/0/content")).contains("Tallinn");
 * }</pre>
 */
public sealed class RegisteredStub permits LiveStub {
  private final MokksyClient server;
  private final String id;
  private final String name;

  RegisteredStub(MokksyClient server, String id, String name) {
    this.server = server;
    this.id = id;
    this.name = name;
  }

  public String id() {
    return id;
  }

  final MokksyClient server() {
    return server;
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
    if (actual != times) throw mismatch(actual, times, null);
  }

  /** Checks that this stub served at least {@code times} requests. */
  public void verifyAtLeast(int times) {
    if (times < 0) throw new IllegalArgumentException("times must be non-negative, got " + times);
    var actual = matchCount();
    if (actual < times) throw mismatch(actual, times, null, true);
  }

  /** Checks that this stub has not served a request. */
  public void verifyNever() {
    verify(0);
  }

  /**
   * Waits up to 5 seconds until this stub has served at least {@code times} requests.
   *
   * @throws IllegalArgumentException if {@code times} is negative
   * @throws AssertionError like {@link #verify(int)} when the timeout passes
   */
  public void awaitRequests(int times) {
    awaitRequests(times, MokksyClient.DEFAULT_AWAIT);
  }

  /**
   * Waits until this stub has served at least {@code times} requests.
   *
   * <pre>{@code
   * stub.awaitRequests(2, Duration.ofSeconds(5));
   * }</pre>
   *
   * @throws IllegalArgumentException if {@code times} is negative
   * @throws AssertionError like {@link #verify(int)} when the timeout passes
   */
  public void awaitRequests(int times, Duration timeout) {
    if (times < 0) throw new IllegalArgumentException("times must be non-negative, got " + times);
    MokksyClient.requireNotNegative(timeout);
    var deadline = System.nanoTime() + timeout.toNanos();
    while (true) {
      var sentAt = System.nanoTime();
      var reply = server.requestsOf(id, MokksyClient.within(deadline - sentAt));
      var actual = Integer.parseInt(reply.headers().firstValue("x-mokksy-count").orElseThrow());
      if (actual >= times) return;
      if (sentAt - deadline >= 0) throw mismatch(actual, times, MokksyClient.within(0));
      MokksyClient.pause(deadline);
    }
  }

  private AssertionError mismatch(int actual, int times, Duration timeout) {
    return mismatch(actual, times, timeout, false);
  }

  private AssertionError mismatch(int actual, int times, Duration timeout, boolean atLeast) {
    String near;
    try {
      var r = server.nearMisses(id, timeout);
      var misses = RecordedRequest.describeMisses(RecordedRequest.listOf(r.body()));
      near = (misses.isEmpty()
          ? "no unmatched request came close to this stub"
          : "Unmatched requests that came closest:\n" + misses) + MokksyClient.droppedNote(r);
    } catch (AssertionError | RuntimeException e) {
      if (timeout == null) throw e;
      // after a wait, a failed lookup must not hide the failed count
      near = "the unmatched requests could not be listed";
    }
    var who = name == null ? id : id + " (" + name + ")";
    return new AssertionError("Stub " + who + " served " + actual + " request(s), expected "
        + (atLeast ? "at least " : "") + times + "; " + near);
  }

  /** Removes the stub; {@code false} if it is already gone, for example a consumed {@code once()} stub. */
  public boolean remove() {
    return server.removeStub(id);
  }
}
