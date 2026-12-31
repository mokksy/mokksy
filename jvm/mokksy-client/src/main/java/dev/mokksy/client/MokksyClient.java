package dev.mokksy.client;

import com.google.gson.JsonParser;
import dev.mokksy.client.a2a.A2AStub;
import dev.mokksy.client.anthropic.Anthropic;
import dev.mokksy.client.gemini.Gemini;
import dev.mokksy.client.mcp.McpStub;
import dev.mokksy.client.ollama.Ollama;
import dev.mokksy.client.openai.OpenAi;
import dev.mokksy.server.Server;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Control client for the Rust {@code mokksy}. All matching, streaming and journaling happen in
 * the server; this class only launches it (or connects to a running one) and talks to
 * {@code /__mokksy/*}.
 *
 * <pre>{@code
 * try (var mokksy = Mokksy.start()) {
 *     mokksy.openai().chat().userMessageContains("hi").replyText("Hello");
 *     // point the OpenAI SDK at mokksy.baseUrl() + "/v1"
 * }
 * }</pre>
 *
 * <p>Tests that share one server stay out of each other's way with a scope each.
 */
public sealed abstract class MokksyClient implements Server permits Mokksy, MokksyScope {
  /** How long a waiting check without an explicit timeout waits. */
  static final Duration DEFAULT_AWAIT = Duration.ofSeconds(5);

  final Server server;
  final HttpClient http;
  /** {@code null} for the whole server. */
  private final String scope;
  private boolean closed;
  private final Map<Object, String> unfinished = Collections.synchronizedMap(new IdentityHashMap<>());
  /** The WebSocket connections {@link #awaitWebSocket} has returned. */
  private final Set<String> handedOut = ConcurrentHashMap.newKeySet();

  MokksyClient(Server server) {
    this(server, HttpClient.newHttpClient(), null);
  }

  MokksyClient(Server server, HttpClient http, String scope) {
    this.server = server;
    this.http = http;
    this.scope = scope;
  }

  void track(Object builder) {
    if (scope == null) return;
    var site = StackWalker.getInstance().walk(frames -> frames
        .filter(f -> !f.getClassName().startsWith("dev.mokksy.client.") || f.getClassName().contains("Test"))
        .findFirst().map(frame -> frame.toStackTraceElement().toString()).orElse("an unknown line"));
    unfinished.put(builder, site);
  }

  void untrack(Object builder) { unfinished.remove(builder); }

  record Remote(String baseUrl) implements Server {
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
   * var ping = mokksy.register("{\"method\":\"GET\",\"path\":\"/ping\",\"reply\":{\"kind\":\"raw\",\"body\":\"pong\"}}");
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

  private HttpStub stub(HttpStub.Method method, String path) {
    return new HttpStub(this, method, path);
  }

  /** Matches GET requests on the given path. */
  public HttpStub get(String path) { return stub(HttpStub.Method.GET, path); }
  /** Matches POST requests on the given path. */
  public HttpStub post(String path) { return stub(HttpStub.Method.POST, path); }
  /** Matches PUT requests on the given path. */
  public HttpStub put(String path) { return stub(HttpStub.Method.PUT, path); }
  /** Matches PATCH requests on the given path. */
  public HttpStub patch(String path) { return stub(HttpStub.Method.PATCH, path); }
  /** Matches DELETE requests on the given path. */
  public HttpStub delete(String path) { return stub(HttpStub.Method.DELETE, path); }
  /** Matches HEAD requests on the given path. */
  public HttpStub head(String path) { return stub(HttpStub.Method.HEAD, path); }
  /** Matches OPTIONS requests on the given path. */
  public HttpStub options(String path) { return stub(HttpStub.Method.OPTIONS, path); }

  /** OpenAI stubs, e.g. {@code openai().chat().model("gpt-6-luna").replyText("Hi")}. */
  public OpenAi openai() {
    return new OpenAi(this);
  }

  /** Anthropic stubs, e.g. {@code anthropic().messages().replyText("Hi")}. */
  public Anthropic anthropic() {
    return new Anthropic(this);
  }

  /** Gemini stubs, e.g. {@code gemini().generateContent().replyText("Hi")}. */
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

  /** A WebSocket endpoint, e.g. {@code webSocket("/realtime").onOpen().reply(script)}. */
  public WebSocketStub webSocket(String path) {
    return new WebSocketStub(this, path);
  }

  /** Waits until a client has connected to the live stub at {@code path}; returns the handle that feeds it. */
  public LiveStream awaitLiveStream(String path, Duration timeout) {
    return new LiveStream(this, awaitStream(path, timeout, false, "live stream"));
  }

  /**
   * Waits until a WebSocket is open on {@code path}; returns the connection, to send to it and await its messages.
   * This client returns each connection once, the oldest open one first. A client of the whole server also gets the
   * connections of every {@link Mokksy#scope()}.
   * Only connections still open are seen, not one that has already closed.
   *
   * <pre>{@code
   * var connection = mokksy.awaitWebSocket("/realtime", Duration.ofSeconds(5));
   * var type = connection.awaitMessage().body("/type");
   * connection.send("{\"type\":\"done\"}").close();
   * }</pre>
   */
  public WebSocketConnection awaitWebSocket(String path, Duration timeout) {
    return new WebSocketConnection(this, awaitStream(path, timeout, true, "WebSocket"));
  }

  private String awaitStream(String path, Duration timeout, boolean webSocket, String what) {
    requireNotNegative(timeout);
    var deadline = System.nanoTime() + timeout.toNanos();
    var query = "/__mokksy/streams?path=" + URLEncoder.encode(path, StandardCharsets.UTF_8);
    long remaining;
    while ((remaining = deadline - System.nanoTime()) > 0) {
      var pending = http.sendAsync(request("GET", query, null, null), HttpResponse.BodyHandlers.ofString());
      try {
        var response = pending.get(remaining, TimeUnit.NANOSECONDS);
        if (response.statusCode() != 200) {
          throw new IllegalStateException("Cannot list streams: " + response.statusCode() + " " + response.body());
        }
        var id = openStream(response.body(), webSocket);
        if (id != null) return id;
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
    throw new IllegalStateException("No " + what + " opened on " + path + " within " + timeout);
  }

  /** The id of the first listed stream of that type, or {@code null}; each WebSocket is given out once. */
  private String openStream(String streams, boolean webSocket) {
    for (var element : JsonParser.parseString(streams).getAsJsonArray()) {
      var open = element.getAsJsonObject();
      // only a WebSocket is listed with a kind
      var id = open.get("id").getAsString();
      if (open.has("kind") == webSocket && (!webSocket || handedOut.add(id))) return id;
    }
    return null;
  }

  /** The events the journal still holds that meet the query, oldest first. */
  public <E extends Event> List<E> events(EventQuery<E> query) {
    return queryEvents(query, query.afterSeq(), 0, null).events();
  }

  /**
   * The first event that meets the query, waiting up to 5 seconds for it to happen.
   *
   * @throws AssertionError listing the latest events when the timeout passes
   */
  public <E extends Event> E awaitEvent(EventQuery<E> query) {
    return awaitEvent(query, DEFAULT_AWAIT);
  }

  /**
   * The first event that meets the query, waiting for it to happen.
   *
   * <pre>{@code
   * var event = mokksy.awaitEvent(EventQuery.request("/payments"), Duration.ofSeconds(10));
   * event.request().body("/amount");
   * }</pre>
   *
   * @throws AssertionError listing the latest events when the timeout passes
   */
  public <E extends Event> E awaitEvent(EventQuery<E> query, Duration timeout) {
    return awaitEvents(query, 1, timeout).get(0);
  }

  /**
   * The first {@code count} events that meet the query, waiting up to 5 seconds for them.
   *
   * @throws IllegalArgumentException if {@code count} is not positive
   * @throws AssertionError listing the latest events when the timeout passes
   */
  public <E extends Event> List<E> awaitEvents(EventQuery<E> query, int count) {
    return awaitEvents(query, count, DEFAULT_AWAIT);
  }

  /**
   * The first {@code count} events that meet the query, oldest first, waiting for them to happen.
   *
   * <pre>{@code
   * var attempts = mokksy.awaitEvents(EventQuery.request("/payments"), 3, Duration.ofSeconds(10));
   * }</pre>
   *
   * @throws IllegalArgumentException if {@code count} is not positive
   * @throws AssertionError listing the latest events when the timeout passes
   */
  public <E extends Event> List<E> awaitEvents(EventQuery<E> query, int count, Duration timeout) {
    if (count < 1) throw new IllegalArgumentException("count must be positive, got " + count);
    requireNotNegative(timeout);
    var found = poll(query, count, timeout, false);
    var size = found.events().size();
    if (size < count) {
      var what = count == 1 ? "No event " + query : "Found " + size + " of " + count + " events " + query;
      throw new AssertionError(what + " within " + timeout + "; " + latestEvents() + found.note());
    }
    return List.copyOf(found.events().subList(0, count));
  }

  /**
   * Checks how many events meet the query.
   *
   * @throws AssertionError on another count, or if events that could meet the query were dropped from the journal
   */
  public void verifyEvents(EventQuery<?> query, int times) {
    if (times < 0) throw new IllegalArgumentException("times must be non-negative, got " + times);
    var found = queryEvents(query, query.afterSeq(), 0, null);
    var actual = found.events().size();
    if (actual != times || !found.note().isEmpty()) {
      throw new AssertionError("Events " + query + ": expected " + times + ", found " + actual + lines(found.events())
          + found.note());
    }
  }

  /**
   * Checks that no event meets the query, now or within {@code during}.
   *
   * @throws AssertionError if one does, or if events that could meet the query were dropped from the journal
   */
  public void verifyNoEvents(EventQuery<?> query, Duration during) {
    requireNotNegative(during);
    var found = poll(query, 1, during, true);
    if (!found.events().isEmpty() || !found.note().isEmpty()) {
      throw new AssertionError("Expected no event " + query + lines(found.events()) + found.note());
    }
  }

  /**
   * Checks that each query has an event recorded after the one matched by the previous query. Other events in between
   * are allowed.
   *
   * <pre>{@code
   * mokksy.verifyOrder(EventQuery.request("/authorize"), EventQuery.request("/capture"));
   * }</pre>
   *
   * @throws AssertionError naming the first query without such an event
   */
  public void verifyOrder(EventQuery<?>... queries) {
    inOrder(Duration.ZERO, queries);
  }

  /**
   * As {@link #verifyOrder}, waiting for events that have not happened yet. All queries share the one timeout.
   *
   * <pre>{@code
   * var events = mokksy.awaitOrder(Duration.ofSeconds(5),
   *     EventQuery.request("/payments"),
   *     EventQuery.webhook(),
   *     EventQuery.webhookReply());
   * }</pre>
   *
   * @return the matched events, one per query
   * @throws AssertionError naming the first query without such an event when the timeout passes
   */
  public List<Event> awaitOrder(Duration timeout, EventQuery<?>... queries) {
    requireNotNegative(timeout);
    return inOrder(timeout, queries);
  }

  private List<Event> inOrder(Duration timeout, EventQuery<?>[] queries) {
    var deadline = System.nanoTime() + timeout.toNanos();
    var matched = new ArrayList<Event>();
    long seq = 0;
    for (var query : queries) {
      // negative once over: the requests of all queries share the one second of grace
      var left = Duration.ofNanos(deadline - System.nanoTime());
      var next = query.after(Math.max(seq, query.afterSeq()));
      // not waiting: the request gets the client's usual time, not that of an elapsed wait
      var found = timeout.isZero() ? queryEvents(next, next.afterSeq(), 1, null) : poll(next, 1, left, false);
      if (found.events().isEmpty()) {
        var after = seq == 0 ? "" : " after #" + seq;
        var within = timeout.isZero() ? "" : " within " + timeout;
        var unknown = found.note().isEmpty() ? "" : found.note() + ", so the result is unknown";
        throw new AssertionError("No event " + query + after + within + "; " + latestEvents() + unknown);
      }
      var event = found.events().get(0);
      matched.add(event);
      seq = event.seq();
    }
    return List.copyOf(matched);
  }

  /** Events, the journal's newest {@code seq}, and a line on dropped events, empty if none. */
  private record Found<E extends Event>(List<E> events, long lastSeq, String note) {}

  private <E extends Event> Found<E> queryEvents(EventQuery<E> query, long after, int limit, Duration timeout) {
    var r = sendWithin(request("POST", "/__mokksy/events/query", query.toJson(after, limit), timeout));
    if (r.statusCode() != 200) throw new IllegalStateException("Cannot query events: " + r.statusCode() + " " + r.body());
    var note = r.headers().firstValue("mokksy-journal-dropped-through")
        .map(seq -> "\nEvents up to #" + seq + " were dropped from the journal")
        .orElse("");
    var lastSeq = Long.parseLong(r.headers().firstValue("mokksy-journal-last-seq").orElseThrow());
    return new Found<>(query.filter(Event.listOf(r.body())), lastSeq, note);
  }

  /** Sends a request of a waiting check: a server that does not answer within its timeout fails the check. */
  private HttpResponse<String> sendWithin(HttpRequest request) {
    var timeout = request.timeout();
    if (timeout.isEmpty()) return send(request);
    // the request's own timeout stops counting at the response headers, so a stalled body would hang
    var pending = http.sendAsync(request, HttpResponse.BodyHandlers.ofString());
    var late = "The server did not answer " + request.uri().getPath() + " in time";
    try {
      return pending.get(timeout.get().toNanos(), TimeUnit.NANOSECONDS);
    } catch (TimeoutException e) {
      pending.cancel(true);
      throw new AssertionError(late, e);
    } catch (ExecutionException e) {
      if (e.getCause() instanceof HttpTimeoutException) throw new AssertionError(late, e.getCause());
      throw new IllegalStateException(e.getCause());
    } catch (InterruptedException e) {
      pending.cancel(true);
      Thread.currentThread().interrupt();
      throw new IllegalStateException(e);
    }
  }

  /** How long one request of a wait may take: what is left of the wait, plus a second to get the last answer. */
  static Duration within(long remainingNanos) {
    return Duration.ofNanos(Math.max(remainingNanos + TimeUnit.SECONDS.toNanos(1), 1));
  }

  /** Pauses between two requests of a wait, never past its deadline. */
  static void pause(long deadline) {
    try {
      TimeUnit.NANOSECONDS.sleep(Math.max(0, Math.min(TimeUnit.MILLISECONDS.toNanos(20), deadline - System.nanoTime())));
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException(e);
    }
  }

  /**
   * Queries until {@code count} events meet the query or the timeout passed before the last query; with
   * {@code stopOnDrop}, also until events are dropped.
   */
  private <E extends Event> Found<E> poll(EventQuery<E> query, int count, Duration timeout, boolean stopOnDrop) {
    var deadline = System.nanoTime() + timeout.toNanos();
    var cursor = query.afterSeq();
    var note = "";
    var events = new ArrayList<E>();
    while (true) {
      var sentAt = System.nanoTime();
      var found = queryEvents(query, cursor, count - events.size(), within(deadline - sentAt));
      events.addAll(found.events());
      // a later query starts past the drop and no longer reports it
      if (note.isEmpty()) note = found.note();
      if (events.size() >= count || stopOnDrop && !note.isEmpty() || sentAt - deadline >= 0) {
        return new Found<>(events, found.lastSeq(), note);
      }
      // only what arrives from now on: the earlier events are already collected or do not meet the query
      cursor = Math.max(found.lastSeq(), cursor);
      pause(deadline);
    }
  }

  private String latestEvents() {
    List<Event> events;
    try {
      events = queryEvents(EventQuery.any(), 0, 0, within(0)).events();
    } catch (AssertionError | RuntimeException e) { // must not replace the failure this explains
      return "the events could not be listed";
    }
    if (events.isEmpty()) return "no events were recorded";
    return "the latest events:" + lines(events.subList(Math.max(0, events.size() - 10), events.size()));
  }

  private static String lines(List<? extends Event> events) {
    var lines = new StringBuilder();
    events.forEach(event -> lines.append("\n  ").append(event));
    return lines.toString();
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

  /**
   * Serves the agent card at {@code /.well-known/agent-card.json}. The card is a native value that becomes a JSON
   * object, such as a {@code Map}, not JSON text.
   */
  public RegisteredStub agentCard(Object card) {
    return agentCard("", card);
  }

  /** Serves the agent card at {@code <prefix>/.well-known/agent-card.json}. */
  public RegisteredStub agentCard(String prefix, Object card) {
    return agentCard(prefix, card, Duration.ZERO);
  }

  /** Like {@link #agentCard(String, Object)}, answering after {@code delay}. */
  public RegisteredStub agentCard(String prefix, Object card, Duration delay) {
    var json = Json.GSON.toJsonTree(card);
    if (!json.isJsonObject()) {
      throw new IllegalArgumentException("agentCard takes a native object such as a Map, not JSON text or " + json);
    }
    var millis = Json.millis(delay, "delay");
    return register("{\"method\":\"GET\",\"path\":" + Json.str(prefix + "/.well-known/agent-card.json")
        + ",\"reply\":{\"kind\":\"raw\"" + (millis != 0 ? ",\"delayMs\":" + millis : "")
        + ",\"body\":" + Json.str(Json.GSON.toJson(json)) + "}}");
  }

  /** MCP stubs on the default {@code /mcp} endpoint. */
  public McpStub mcp() {
    return mcp("/mcp");
  }

  /** MCP stubs on {@code POST <path>}; give each test its own path to share one server safely. */
  public McpStub mcp(String path) {
    return new McpStub(this, path);
  }

  /** Removes one stub by the id returned from registration. */
  public boolean removeStub(String id) {
    return send("DELETE", "/__mokksy/stubs/" + URLEncoder.encode(id, StandardCharsets.UTF_8).replace("+", "%20"), null).statusCode() == 204;
  }

  /** Removes all stubs and requests; on a {@link Mokksy#scope()}, only its own. */
  public void reset() {
    var r = send("POST", "/__mokksy/reset", null);
    if (r.statusCode() / 100 != 2) throw new IllegalStateException("Reset failed: " + r.statusCode() + " " + r.body());
  }

  /**
   * Received requests the journal still holds, oldest first; on a {@link Mokksy#scope()}, only its own.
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
   * fails if the journal dropped unmatched requests to keep within its limits. Unmatched WebSocket messages are not
   * counted: use {@link #verifyNoUnexpectedMessages()}.
   */
  public void verifyNoUnexpectedRequests() {
    var r = journalResponse("/__mokksy/unmatched");
    var note = droppedNote(r);
    var unmatched = RecordedRequest.listOf(r.body());
    if (!note.isEmpty() || !unmatched.isEmpty()) {
      throw new AssertionError("Unexpected requests:\n" + RecordedRequest.describeMisses(unmatched) + note);
    }
  }

  /**
   * Fails if a WebSocket message arrived that matched no stub, listing each with its text and the conditions its
   * closest stub failed; also fails if the journal dropped unmatched messages to keep within its limits.
   *
   * <pre>{@code
   * mokksy.verifyNoUnexpectedMessages();
   * }</pre>
   */
  public void verifyNoUnexpectedMessages() {
    var r = journalResponse("/__mokksy/unmatched/messages");
    var note = droppedNote(r, "messages");
    var unmatched = RecordedRequest.listOf(r.body());
    if (!note.isEmpty() || !unmatched.isEmpty()) {
      throw new AssertionError("Unexpected messages:\n" + RecordedRequest.describeMisses(unmatched) + note);
    }
  }

  /** Fails if a registered stub has not matched any request since the journal was last cleared. */
  public void verifyNoUnmatchedStubs() {
    var r = send("GET", "/__mokksy/stubs", null);
    if (r.statusCode() != 200) throw new IllegalStateException("Cannot list stubs: " + r.statusCode() + " " + r.body());
    var unmatched = new StringBuilder();
    for (var element : JsonParser.parseString(r.body()).getAsJsonArray()) {
      var stub = element.getAsJsonObject();
      if (stub.get("matchCount").getAsLong() != 0) continue;
      var name = Json.text(stub, "name");
      var label = name.isEmpty() ? "" : " (" + name + ")";
      var route = Json.text(stub, "method") + " " + Json.text(stub, "path");
      unmatched.append("\n  " + (Json.text(stub, "id") + label + " " + route).stripTrailing());
    }
    if (!unmatched.isEmpty()) throw new AssertionError("Stubs that matched no request:" + unmatched);
  }

  /** The requests one stub served: how many, and their journal entries as a JSON array. */
  HttpResponse<String> requestsOf(String stubId) {
    return requestsOf(stubId, null);
  }

  /** As {@link #requestsOf(String)}; with a {@code timeout}, a server that does not answer fails the check. */
  HttpResponse<String> requestsOf(String stubId, Duration timeout) {
    var encoded = URLEncoder.encode(stubId, StandardCharsets.UTF_8);
    var r = sendWithin(request("GET", "/__mokksy/requests?stub=" + encoded, null, timeout));
    if (r.statusCode() != 200) throw new IllegalStateException("Cannot read requests: " + r.statusCode() + " " + r.body());
    return r;
  }

  /** The {@code /unmatched} reply for one closest stub. */
  HttpResponse<String> nearMisses(String closestStubId, Duration timeout) {
    var path = "/__mokksy/unmatched?stub=" + URLEncoder.encode(closestStubId, StandardCharsets.UTF_8);
    var r = sendWithin(request("GET", path, null, timeout));
    if (r.statusCode() != 200) throw new IllegalStateException("Cannot read " + path + ": " + r.statusCode() + " " + r.body());
    return r;
  }

  static void requireNotNegative(Duration timeout) {
    if (timeout.isNegative()) throw new IllegalArgumentException("timeout must not be negative, got " + timeout);
  }

  /** A line saying how many unmatched requests the journal dropped, or nothing. */
  static String droppedNote(HttpResponse<String> unmatched) {
    return droppedNote(unmatched, "requests");
  }

  private static String droppedNote(HttpResponse<String> unmatched, String what) {
    return unmatched.headers().firstValue("mokksy-journal-dropped-unmatched")
        .map(n -> "\n" + n + " unmatched " + what + " were dropped from the journal")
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

  /**
   * Stops a server this client started. On a scope, removes its stubs and requests, then fails if a builder was left
   * without a reply, naming the lines that created them.
   *
   * @throws IllegalStateException for unfinished builders
   */
  @Override
  public void close() {
    if (scope == null) {
      server.close();
    } else if (!closed) {
      reset();
      closed = true;
      synchronized (unfinished) {
        if (!unfinished.isEmpty()) {
          var sites = unfinished.values().stream().sorted().collect(Collectors.joining("\n  "));
          unfinished.clear();
          throw new IllegalStateException("Unfinished stub: a builder was neither extended nor answered, created\n  " + sites);
        }
      }
    }
  }

  private HttpResponse<String> send(String method, String path, String body) {
    return send(request(method, path, body, null));
  }

  private HttpResponse<String> send(HttpRequest request) {
    try {
      return http.send(request, HttpResponse.BodyHandlers.ofString());
    } catch (IOException e) {
      throw new IllegalStateException(e);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException(e);
    }
  }

  private HttpRequest request(String method, String path, String body, Duration timeout) {
    var filter = scope == null ? "" : (path.contains("?") ? "&" : "?") + "scope=" + scope;
    var builder = HttpRequest.newBuilder(URI.create(server.baseUrl() + path + filter));
    if (timeout != null) builder.timeout(timeout);
    return builder
        .method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body))
        .header("content-type", "application/json")
        .build();
  }
}
