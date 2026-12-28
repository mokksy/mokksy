package dev.mokksy.client;

import com.google.gson.JsonParser;
import dev.mokksy.client.a2a.A2AStub;
import dev.mokksy.client.anthropic.Anthropic;
import dev.mokksy.client.gemini.Gemini;
import dev.mokksy.client.mcp.McpStub;
import dev.mokksy.client.ollama.Ollama;
import dev.mokksy.client.openai.OpenAi;
import dev.mokksy.server.Server;
import dev.mokksy.server.ServerBinary;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.TimeUnit;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.List;

/**
 * Control client for the Rust {@code mokksy}. All matching, streaming and journaling happen in
 * the server; this class only launches it (or connects to a running one) and talks to
 * {@code /__mokksy/*}.
 *
 * <pre>{@code
 * try (var mokksy = MokksyServer.start()) {
 *     mokksy.openai().chat().userMessageContains("hi").replyText("Hello");
 *     // point the OpenAI SDK at mokksy.baseUrl() + "/v1"
 * }
 * }</pre>
 *
 * <p>Tests that share one server stay out of each other's way with a {@link #scope()} each.
 */
public final class MokksyServer implements Server {
  private final Server server;
  private final HttpClient http;
  /** {@code null} for the whole server. */
  private final String scope;

  private MokksyServer(Server server) {
    this(server, HttpClient.newHttpClient(), null);
  }

  private MokksyServer(Server server, HttpClient http, String scope) {
    this.server = server;
    this.http = http;
    this.scope = scope;
  }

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
  public MokksyServer scope() {
    return new MokksyServer(server, http, java.util.UUID.randomUUID().toString());
  }

  /** Starts a local server from the binary that {@link ServerBinary#path()} finds. */
  public static MokksyServer start() {
    return new MokksyServer(ServerBinary.start());
  }

  /** Starts a local server from the given binary. */
  public static MokksyServer start(String binary) {
    return new MokksyServer(ServerBinary.start(binary));
  }

  /** Connects to {@code MOKKSY_URL} when set, otherwise starts a local server. */
  public static MokksyServer open() {
    return open(null, null);
  }

  /** Uses explicit settings before environment settings. Closing a remote connection leaves its server running. */
  public static MokksyServer open(String url, String binary) {
    // [CLIENT-12]
    var selectedUrl = url != null ? url : System.getenv("MOKKSY_URL");
    if (selectedUrl != null) return connect(selectedUrl);
    return binary != null ? start(binary) : start();
  }

  private static MokksyServer shared;
  private static boolean sharedHookRegistered;

  /**
   * The one server of this JVM, started by {@link #open()} on first use and shared by every caller, for
   * example all test classes of a suite. It stops on {@link #stopShared()} or when the JVM exits. The
   * returned view is cheap, and its {@link #close()} leaves the server running.
   */
  public static synchronized MokksyServer shared() {
    if (shared == null) {
      shared = open();
      if (!sharedHookRegistered) {
        sharedHookRegistered = true;
        Runtime.getRuntime().addShutdownHook(new Thread(MokksyServer::stopShared, "mokksy-shared-stop"));
      }
    }
    return new MokksyServer(new Remote(shared.baseUrl()), shared.http, null);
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
   * var mokksy = MokksyServer.connect("http://mokksy.internal:4242");
   * }</pre>
   */
  public static MokksyServer connect(String baseUrl) {
    // a relative URL must not reach the health request: it could hit an unrelated service
    var uri = URI.create(baseUrl);
    if (uri.getHost() == null || !("http".equalsIgnoreCase(uri.getScheme()) || "https".equalsIgnoreCase(uri.getScheme()))) {
      throw new IllegalArgumentException("Not an absolute http(s) URL: '" + baseUrl + "'");
    }
    var end = baseUrl.length();
    while (end > 0 && baseUrl.charAt(end - 1) == '/') end--; // linear, unlike "/+$" (CodeQL java/polynomial-redos)
    var client = new MokksyServer(new Remote(baseUrl.substring(0, end)));
    var health = HttpRequest.newBuilder(URI.create(client.baseUrl() + "/__mokksy/health"))
        .timeout(java.time.Duration.ofSeconds(5))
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

  private record Remote(String baseUrl) implements Server {
    @Override
    public void close() {
      // somebody else runs it
    }
  }

  /** Where to point the SDK under test. */
  @Override
  public String baseUrl() {
    return scope == null ? server.baseUrl() : server.baseUrl() + "/__scope/" + scope;
  }

  /**
   * Registers a stub given as JSON (see the server's stub schema), for anything the builders do not cover.
   *
   * <pre>{@code
   * var ping = mokksy.register("{\"method\":\"GET\",\"path\":\"/ping\",\"respond\":{\"kind\":\"raw\",\"body\":\"pong\"}}");
   * // ...a client sends GET /ping and gets "pong"...
   * ping.verify(1);
   * }</pre>
   *
   * @throws IllegalStateException with the server's answer if it rejects the stub
   */
  public RegisteredStub register(String stubJson) {
    var r = send("POST", "/__mokksy/stubs", stubJson);
    if (r.statusCode() != 201) {
      throw new IllegalStateException("Stub rejected: " + r.statusCode() + " " + r.body());
    }
    var id = JsonParser.parseString(r.body()).getAsJsonObject().get("id").getAsString();
    var name = JsonParser.parseString(stubJson).getAsJsonObject().get("name");
    return new RegisteredStub(this, id, name == null || name.isJsonNull() ? null : name.getAsString());
  }

  /** Matches an HTTP method and exact path, e.g. {@code stub(HttpStub.Method.GET, "/health").reply("ok")}. */
  public HttpStub stub(HttpStub.Method method, String path) {
    return new HttpStub(this, method, path);
  }

  /** OpenAI stubs, e.g. {@code openai().chat().model("gpt-6-luna").replyText("Hi")}. */
  public OpenAi openai() {
    return new OpenAi(this);
  }

  /** Anthropic stubs, e.g. {@code anthropic().messages().replyText("Hi")}. */
  public Anthropic anthropic() {
    return new Anthropic(this);
  }

  /** Gemini stubs, e.g. {@code gemini().generate(path).replyText("Hi")}. */
  public Gemini gemini() {
    return new Gemini(this);
  }

  /** Ollama stubs, e.g. {@code ollama().generate().promptContains("joke").replyText("Knock knock")}. */
  public Ollama ollama() {
    return new Ollama(this);
  }

  /** Scripted or live stream at a concrete POST path. */
  public StreamStub stream(String path) {
    return new StreamStub(this, path);
  }

  /** Waits until a client has connected to the live stub at {@code path}; returns the handle that feeds it. */
  public LiveStream awaitLiveStream(String path, java.time.Duration timeout) {
    var deadline = System.nanoTime() + timeout.toNanos();
    var id = java.util.regex.Pattern.compile("\"id\":\"([^\"]+)\"");
    var query = "/__mokksy/streams?path=" + URLEncoder.encode(path, StandardCharsets.UTF_8);
    long remaining;
    while ((remaining = deadline - System.nanoTime()) > 0) {
      var pending = http.sendAsync(request("GET", query, null), HttpResponse.BodyHandlers.ofString());
      try {
        var open = id.matcher(pending.get(remaining, TimeUnit.NANOSECONDS).body());
        if (open.find()) return new LiveStream(this, open.group(1));
        TimeUnit.NANOSECONDS.sleep(Math.min(TimeUnit.MILLISECONDS.toNanos(20), deadline - System.nanoTime()));
      } catch (TimeoutException e) {
        pending.cancel(true);
        break;
      } catch (InterruptedException e) {
        pending.cancel(true);
        Thread.currentThread().interrupt();
        throw new IllegalStateException(e);
      } catch (ExecutionException e) {
        throw new IllegalStateException(e.getCause());
      }
    }
    throw new IllegalStateException("No live stream opened on " + path + " within " + timeout);
  }

  void streamCommand(String id, String commandJson) {
    var path = "/__mokksy/streams/" + URLEncoder.encode(id, StandardCharsets.UTF_8).replace("+", "%20") + "/commands";
    var r = send("POST", path, commandJson);
    if (r.statusCode() != 204) {
      throw new IllegalStateException("Stream command rejected: " + r.statusCode() + " " + r.body());
    }
  }

  /** A2A JSON-RPC stubs on {@code POST /}. */
  public A2AStub a2a() {
    return a2a("/");
  }

  /** A2A stubs on {@code POST <path>}; give each test its own path to share one server safely. */
  public A2AStub a2a(String path) {
    return new A2AStub(this, path);
  }

  /** Serves the agent card at {@code /.well-known/agent-card.json}. */
  public RegisteredStub agentCard(String cardJson) {
    return agentCard("", cardJson);
  }

  /** Serves the agent card at {@code <prefix>/.well-known/agent-card.json}. */
  public RegisteredStub agentCard(String prefix, String cardJson) {
    return agentCard(prefix, cardJson, java.time.Duration.ZERO);
  }

  /** Like {@link #agentCard(String, String)}, answering after {@code delay}. */
  public RegisteredStub agentCard(String prefix, String cardJson, java.time.Duration delay) {
    return register("{\"method\":\"GET\",\"path\":" + Json.str(prefix + "/.well-known/agent-card.json")
        + ",\"respond\":{\"kind\":\"raw\"" + (delay.toMillis() != 0 ? ",\"delayMs\":" + delay.toMillis() : "")
        + ",\"body\":" + Json.str(cardJson) + "}}");
  }

  /** MCP stubs on the default {@code /mcp} endpoint. */
  public McpStub mcp() {
    return mcp("/mcp");
  }

  public McpStub mcp(String path) {
    return new McpStub(this, path);
  }

  /** Removes one stub by the id returned from registration. */
  public boolean removeStub(String id) {
    return send("DELETE", "/__mokksy/stubs/" + URLEncoder.encode(id, StandardCharsets.UTF_8).replace("+", "%20"), null).statusCode() == 204;
  }

  /** Removes all stubs and requests; on a {@link #scope()}, only its own. */
  public void reset() {
    var r = send("POST", "/__mokksy/reset", null);
    if (r.statusCode() / 100 != 2) throw new IllegalStateException("Reset failed: " + r.statusCode() + " " + r.body());
  }

  /**
   * Received requests the journal still holds, oldest first; on a {@link #scope()}, only its own.
   *
   * @throws IllegalStateException if the server refuses
   */
  public List<RecordedRequest> requests() {
    return journal("/__mokksy/requests");
  }

  /**
   * Requests that matched no stub and are still in the journal, oldest first, each with the stub that came closest.
   *
   * @throws IllegalStateException if the server refuses
   */
  public List<RecordedRequest> unmatchedRequests() {
    return journal("/__mokksy/unmatched");
  }

  /**
   * Fails if a request arrived that matched no stub, listing each with the conditions its closest stub failed; also
   * fails if the journal dropped unmatched requests to keep within its limits.
   */
  public void verifyNoUnexpectedRequests() {
    var r = journalResponse("/__mokksy/unmatched");
    var note = droppedNote(r);
    var unmatched = RecordedRequest.listOf(r.body());
    if (!note.isEmpty() || !unmatched.isEmpty()) {
      throw new AssertionError("Unexpected requests:\n" + RecordedRequest.describeMisses(unmatched) + note);
    }
  }

  /** Fails if a registered stub has not matched any request since the journal was last cleared. */
  public void verifyNoUnmatchedStubs() {
    var r = send("GET", "/__mokksy/stubs", null);
    if (r.statusCode() != 200 || r.body().contains("\"matchCount\":0")) {
      throw new AssertionError("Unmatched stubs: " + r.body());
    }
  }

  /** The requests one stub served: how many, and their journal entries as a JSON array. */
  HttpResponse<String> requestsOf(String stubId) {
    var encoded = java.net.URLEncoder.encode(stubId, java.nio.charset.StandardCharsets.UTF_8);
    var r = send("GET", "/__mokksy/requests?stub=" + encoded, null);
    if (r.statusCode() != 200) throw new IllegalStateException("Cannot read requests: " + r.statusCode() + " " + r.body());
    return r;
  }

  /** The {@code /unmatched} reply for one closest stub. */
  HttpResponse<String> nearMisses(String closestStubId) {
    return journalResponse("/__mokksy/unmatched?stub=" + URLEncoder.encode(closestStubId, StandardCharsets.UTF_8));
  }

  /** A line saying how many unmatched requests the journal dropped, or nothing. */
  static String droppedNote(HttpResponse<String> unmatched) {
    return unmatched.headers().firstValue("mokksy-journal-dropped-unmatched")
        .map(n -> "\n" + n + " unmatched requests were dropped from the journal")
        .orElse("");
  }

  private List<RecordedRequest> journal(String path) {
    return RecordedRequest.listOf(journalResponse(path).body());
  }

  private HttpResponse<String> journalResponse(String path) {
    var r = send("GET", path, null);
    if (r.statusCode() != 200) throw new IllegalStateException("Cannot read " + path + ": " + r.statusCode() + " " + r.body());
    return r;
  }

  /** Stops a server this client started; on a {@link #scope()}, only removes the scope's stubs and requests. */
  @Override
  public void close() {
    if (scope == null) {
      server.close();
    } else {
      reset();
    }
  }

  private HttpResponse<String> send(String method, String path, String body) {
    try {
      return http.send(request(method, path, body), HttpResponse.BodyHandlers.ofString());
    } catch (IOException e) {
      throw new IllegalStateException(e);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException(e);
    }
  }

  private HttpRequest request(String method, String path, String body) {
    var filter = scope == null ? "" : (path.contains("?") ? "&" : "?") + "scope=" + scope;
    return HttpRequest.newBuilder(URI.create(server.baseUrl() + path + filter))
        .method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body))
        .header("content-type", "application/json")
        .build();
  }
}
