package dev.mokksy.server;

/**
 * A running mokksy: one this JVM started with {@link ServerBinary#start()}, or one somebody
 * else runs.
 *
 * <pre>{@code
 * try (Server server = ServerBinary.start()) {
 *     var health = server.baseUrl() + "/__mokksy/health";
 * }
 * }</pre>
 */
public interface Server extends AutoCloseable {
  /** Server root, e.g. {@code http://127.0.0.1:54321}. */
  String baseUrl();

  /** Stops the server if this JVM started it; otherwise does nothing. */
  @Override
  void close();
}
