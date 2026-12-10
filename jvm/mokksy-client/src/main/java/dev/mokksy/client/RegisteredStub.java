package dev.mokksy.client;

/**
 * A stub on the server, returned by every {@code reply*} method.
 *
 * <pre>{@code
 * var weather = mokksy.openai().chat().userMessageContains("weather").replyText("Sunny");
 * // ... run the code under test
 * assertThat(weather.matchCount()).isEqualTo(1);
 * assertThat(weather.requests()).contains("Tallinn");
 * }</pre>
 */
public final class RegisteredStub {
  private final MokksyServer server;
  private final String id;

  RegisteredStub(MokksyServer server, String id) {
    this.server = server;
    this.id = id;
  }

  public String id() {
    return id;
  }

  /** How many requests this stub has served since the request log was last cleared. */
  public int matchCount() {
    return Integer.parseInt(server.requestsOf(id).headers().firstValue("x-mokksy-count").orElseThrow());
  }

  /** The requests this stub served, as a JSON array of {@code {method, path, headers, query, body}}. */
  public String requests() {
    return server.requestsOf(id).body();
  }

  /** Removes the stub; {@code false} if it is already gone, for example a consumed {@code once()} stub. */
  public boolean remove() {
    return server.removeStub(id);
  }
}
