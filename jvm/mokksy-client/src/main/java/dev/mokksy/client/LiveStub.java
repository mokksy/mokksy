package dev.mokksy.client;

import java.time.Duration;
import java.util.function.Function;

/**
 * A registered stub that holds its connections open, so the test can drive them.
 *
 * <pre>{@code
 * LiveStub<LiveSse> events = mokksy.sse("/events").replyLive();
 * // ... the client connects
 * events.awaitConnection(Duration.ofSeconds(5)).send("hi").close();
 * }</pre>
 *
 * @param <C> the handle of one connection
 */
public final class LiveStub<C> extends RegisteredStub {
  private final Function<String, C> connection;

  LiveStub(MokksyClient server, String id, String name, Function<String, C> connection) {
    super(server, id, name);
    this.connection = connection;
  }

  /**
   * Waits until a connection this stub opened is still open and returns its handle. Each connection is returned once,
   * the oldest first, so a second call waits for the client to connect again.
   *
   * @throws IllegalArgumentException if {@code timeout} is negative
   * @throws IllegalStateException when the timeout passes or the server refuses
   */
  public C awaitConnection(Duration timeout) {
    return connection.apply(server().awaitStream(id(), timeout));
  }
}
