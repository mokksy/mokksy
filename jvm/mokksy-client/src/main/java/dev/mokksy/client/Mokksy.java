package dev.mokksy.client;

import dev.mokksy.server.Server;
import dev.mokksy.server.ServerBinary;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.UUID;

/** A Mokksy server handle; use {@link #scope()} to isolate a test. */
public final class Mokksy extends MokksyClient {
  private Mokksy(Server server) { super(server); }
  private Mokksy(Server server, HttpClient http, String scope) { super(server, http, scope); }

  /**
   * A private view of this server: its stubs answer only requests sent to its {@link #baseUrl()}, and its
   * request log, verifications and {@link #reset()} cover only those. Stubs registered on the whole server
   * still answer in every scope, after the scope's own. {@link #close()} removes what the scope holds and
   * leaves the server running.
   *
   * <pre>{@code
   * try (var scope = mokksy.scope()) {
   *     scope.openai().chat().replyText("Hello");
   *     // point the OpenAI SDK at scope.baseUrl() + "/v1"
   *     scope.verifyNoUnexpectedRequests();
   * }
   * }</pre>
   */
  public MokksyScope scope() {
    return new MokksyScope(server, http, UUID.randomUUID().toString());
  }

  /** Starts a local server from the binary that {@link ServerBinary#path()} finds. */
  public static Mokksy start() {
    return new Mokksy(ServerBinary.start());
  }

  /** Starts a local server from the given binary. */
  public static Mokksy start(String binary) {
    return new Mokksy(ServerBinary.start(binary));
  }

  /** Connects to {@code MOKKSY_URL} when set, otherwise starts a local server. */
  public static Mokksy open() {
    return open(null, null);
  }

  /** Uses explicit settings before environment settings. Closing a remote connection leaves its server running. */
  public static Mokksy open(String url, String binary) {
    // [CLIENT-12]
    var selectedUrl = url != null ? url : System.getenv("MOKKSY_URL");
    if (selectedUrl != null) return connect(selectedUrl);
    return binary != null ? start(binary) : start();
  }

  private static Mokksy shared;
  private static boolean sharedHookRegistered;

  /**
   * The one server of this JVM, started by {@link #open()} on first use and shared by every caller, for
   * example all test classes of a suite. It stops on {@link #stopShared()} or when the JVM exits. The
   * returned view is cheap, and its {@link #close()} leaves the server running.
   */
  public static synchronized Mokksy shared() {
    if (shared == null) {
      shared = open();
      if (!sharedHookRegistered) {
        sharedHookRegistered = true;
        Runtime.getRuntime().addShutdownHook(new Thread(Mokksy::stopShared, "mokksy-shared-stop"));
      }
    }
    return new Mokksy(new Remote(shared.baseUrl()), shared.http, null);
  }

  /** Stops the server of {@link #shared()}, if it was started; the next {@code shared()} starts a new one. */
  public static synchronized void stopShared() {
    if (shared != null) {
      var server = shared;
      shared = null;
      server.close();
    }
  }

  /**
   * Connects to a server that is already running, for example in a container. {@link #close()} leaves
   * it running. {@link #reset()} and {@link #verifyNoUnexpectedRequests()} cover all of its clients.
   *
   * <pre>{@code
   * var mokksy = Mokksy.connect("http://mokksy.internal:4242");
   * }</pre>
   */
  public static Mokksy connect(String baseUrl) {
    requireAbsoluteHttp(baseUrl);
    var end = baseUrl.length();
    while (end > 0 && baseUrl.charAt(end - 1) == '/') end--; // linear, unlike "/+$" (CodeQL java/polynomial-redos)
    var client = new Mokksy(new Remote(baseUrl.substring(0, end)));
    var health = HttpRequest.newBuilder(URI.create(client.baseUrl() + "/__mokksy/health"))
        .timeout(Duration.ofSeconds(5))
        .build();
    var failure = "Cannot reach mokksy at " + baseUrl;
    try {
      var status = client.http.send(health, HttpResponse.BodyHandlers.discarding()).statusCode();
      if (status != 200) {
        throw new IllegalStateException(failure + ": health check returned " + status);
      }
    } catch (IOException e) {
      throw new IllegalStateException(failure, e);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException(failure, e);
    }
    return client;
  }

  /** A relative URL must not reach the health request: it could hit an unrelated service. */
  private static void requireAbsoluteHttp(String url) {
    var uri = URI.create(url);
    if (uri.getHost() == null || !("http".equalsIgnoreCase(uri.getScheme()) || "https".equalsIgnoreCase(uri.getScheme()))) {
      throw new IllegalArgumentException("Not an absolute http(s) URL: '" + url + "'");
    }
  }
}
