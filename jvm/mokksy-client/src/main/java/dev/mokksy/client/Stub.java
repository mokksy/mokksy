package dev.mokksy.client;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * Base fluent builder of a stub: what it matches and how it is served. Subclasses add matchers and the
 * {@code reply*} methods that register it. {@link #body} takes a JSON pointer extended with {@code *} and
 * {@code [key=value]} filters, {@code **} (the value and all its descendants) and {@code {a,b}} (either key),
 * e.g. {@code /messages/[role=user]/content}.
 *
 * <p>Builders are immutable: every method that returns the builder returns a changed copy, so one can be reused.
 *
 * <pre>{@code
 * var chat = mokksy.openai().chat().model("gpt-6-luna");
 * chat.once().replyError(429, "Slow down");
 * chat.replyText("Hi"); // not once
 * }</pre>
 *
 * @param <S> the builder itself
 */
public abstract class Stub<S extends Stub<S>> implements Cloneable {
  private final MokksyClient server;
  private final String method;
  private final String path;
  private List<JsonObject> matchers = List.of();
  /** The condition each single-valued matcher added, by pointer. */
  private Map<String, JsonObject> shortcuts = Map.of();
  private Map<String, String> headers = Map.of();
  private Map<String, String> query = Map.of();
  private Integer priority;
  private String name;
  private List<String> bodyContains = List.of();
  private Boolean recordResponse;
  private boolean once;

  protected Stub(MokksyClient server, String method, String path) {
    this.server = server;
    this.method = method;
    this.path = path;
    server.track(this);
  }

  @SuppressWarnings("unchecked")
  private S self() {
    return (S) this;
  }

  /**
   * A shallow copy of this builder, of the same class: a builder method changes the copy and returns it. Replace a
   * collection field of the copy; never mutate it.
   */
  @SuppressWarnings("unchecked")
  protected final S copy() {
    try {
      var next = (S) clone();
      server.untrack(this);
      server.track(next);
      return next;
    } catch (CloneNotSupportedException e) {
      throw new AssertionError(e);
    }
  }

  final MokksyClient server() {
    return server;
  }

  protected final String path() {
    return path;
  }

  /** Moves what this builder matches to {@code target}, a builder of another kind. */
  final void moveTo(Stub<?> target) {
    target.matchers = matchers;
    target.shortcuts = shortcuts;
    target.headers = headers;
    target.query = query;
    target.priority = priority;
    target.name = name;
    target.bodyContains = bodyContains;
    target.recordResponse = recordResponse;
    target.once = once;
    server.untrack(this);
  }

  private static <T> List<T> append(List<T> list, T item) {
    var copy = new ArrayList<>(list);
    copy.add(item);
    return copy;
  }

  private static Map<String, String> put(Map<String, String> map, String key, String value) {
    var copy = new LinkedHashMap<>(map);
    copy.put(Objects.requireNonNull(key), Objects.requireNonNull(value));
    return copy;
  }

  /**
   * Requires the body value at {@code pointer} to equal a native value (a String is a JSON string) or to meet a
   * condition such as {@code Match.contains("urgent")}.
   */
  public S body(String pointer, Object value) {
    Stub<S> next = copy();
    next.matchers = append(matchers, Match.matcher(pointer, value));
    return next.self();
  }

  /** As {@link #body}, replacing what an earlier call for this pointer added; backs {@code model} and the like. */
  protected final S only(String pointer, Object value) {
    Stub<S> next = copy();
    var condition = Match.matcher(pointer, value);
    var previous = shortcuts.get(pointer);
    var list = new ArrayList<>(matchers);
    if (previous == null) list.add(condition);
    else list.replaceAll(m -> m == previous ? condition : m);
    var index = new LinkedHashMap<>(shortcuts);
    index.put(pointer, condition);
    next.matchers = list;
    next.shortcuts = index;
    return next.self();
  }

  /** Requires the raw, unescaped request body text to contain {@code text}; JSON escapes are not decoded. */
  public S bodyContains(String text) {
    Stub<S> next = copy();
    next.bodyContains = append(bodyContains, Objects.requireNonNull(text));
    return next.self();
  }

  /**
   * Requires a request header with exactly this value; the name is case-insensitive.
   *
   * <pre>{@code
   * mokksy.openai().chat().header("authorization", "Bearer team-a").replyText("Hi");
   * }</pre>
   */
  public S header(String name, String value) {
    Stub<S> next = copy();
    next.headers = put(headers, name, value);
    return next.self();
  }

  /** Requires an exact query parameter value. */
  public S query(String name, String value) {
    Stub<S> next = copy();
    next.query = put(query, name, value);
    return next.self();
  }

  /** Breaks ties between stubs with the same specificity; an error reply has priority 1 unless set. */
  public S priority(int priority) {
    Stub<S> next = copy();
    next.priority = priority;
    return next.self();
  }

  /** Names the stub for diagnostics. */
  public S named(String name) {
    Stub<S> next = copy();
    next.name = Objects.requireNonNull(name);
    return next.self();
  }

  /** Serves a single request, then removes the stub. */
  public S once() {
    Stub<S> next = copy();
    next.once = true;
    return next.self();
  }

  /**
   * Whether the journal keeps the bodies of replies to this stub, and records each frame of a streamed one; overrides
   * the server's {@code MOKKSY_JOURNAL_RESPONSES}.
   *
   * <pre>{@code
   * mokksy.get("/weather").recordResponse(true).replyText("sunny");
   * mokksy.awaitEvent(EventQuery.response().path("/weather")).body(); // "sunny"
   * }</pre>
   */
  public S recordResponse(boolean recordResponse) {
    Stub<S> next = copy();
    next.recordResponse = recordResponse;
    return next.self();
  }

  /** What one reply adds to the request side of its stub. */
  protected record Route(String path, boolean pathIsRegex, List<JsonObject> match) {
    public Route {}

    /** The builder's own path and matchers. */
    public static final Route SAME = new Route(null, false, List.of());

    /** With one more condition after those of the builder. */
    public static Route matching(JsonObject condition) {
      return new Route(null, false, List.of(condition));
    }
  }

  /** The members {@code configure} sets on {@code options}. */
  protected static <O extends ReplyFields<O>> JsonObject configured(O options, Consumer<? super O> configure) {
    return ReplyFields.configure(options, configure);
  }

  /** The JSON form of a native value. */
  protected static JsonElement tree(Object value) {
    return Json.GSON.toJsonTree(value);
  }

  /** The members a lambda of {@link ReplyOptions} sets. */
  protected static JsonObject options(Consumer<? super ReplyOptions> configure) {
    return configured(new ReplyOptions(), configure);
  }

  /** The condition on the request's {@code stream} flag; {@code whenMissing} is what an absent flag means. */
  protected static JsonObject streamIs(boolean value, boolean whenMissing) {
    var condition = new JsonObject();
    condition.addProperty("path", "/stream");
    condition.addProperty(value == whenMissing ? "equalsOrMissing" : "equals", value);
    return condition;
  }

  /** Registers the stub with a reply of {@code kind}; every {@code reply*} method ends here. */
  protected RegisteredStub answer(String kind, JsonObject fields, Route route) {
    return register(kind, fields, route, priority != null ? priority : 0);
  }

  /** As {@link #answer}, for a reply whose connections the test drives. */
  final <C> LiveStub<C> answerLive(String kind, JsonObject fields, Function<String, C> connection) {
    var stub = answer(kind, fields, Route.SAME);
    return new LiveStub<>(server, stub.id(), name, connection);
  }

  /**
   * As {@link #answer}, for an error: priority 1 wins against an equally specific reply. Where the replies carry a
   * {@code stream} condition, {@code offset} adds an always-true one, as specificity is compared before priority.
   */
  final RegisteredStub answerError(String kind, JsonObject fields, Route route, boolean offset) {
    if (offset) {
      var always = new JsonObject();
      always.addProperty("path", "method");
      always.addProperty("equals", method);
      route = new Route(route.path(), route.pathIsRegex(), append(route.match(), always));
    }
    return register(kind, fields, route, priority != null ? priority : 1);
  }

  /** Adds what every reply of this builder carries. */
  void complete(JsonObject reply) {}

  static int requireErrorStatus(int status) {
    if (status < 400 || status > 599) throw new IllegalArgumentException("Expected an error status from 400 to 599");
    return status;
  }

  private static void addUnlessEmpty(JsonObject stub, String name, Object collection) {
    var json = Json.GSON.toJsonTree(collection);
    var empty = json.isJsonArray() ? json.getAsJsonArray().isEmpty() : json.getAsJsonObject().isEmpty();
    if (!empty) stub.add(name, json);
  }

  private RegisteredStub register(String kind, JsonObject fields, Route route, int priority) {
    var stub = new JsonObject();
    if (method != null) stub.addProperty("method", method);
    stub.addProperty("path", route.path() != null ? route.path() : path);
    if (route.pathIsRegex()) stub.addProperty("pathIsRegex", true);
    if (name != null) stub.addProperty("name", name);
    addUnlessEmpty(stub, "headers", headers);
    addUnlessEmpty(stub, "query", query);
    addUnlessEmpty(stub, "bodyContains", bodyContains);
    var match = new ArrayList<>(matchers);
    match.addAll(route.match());
    addUnlessEmpty(stub, "match", match);
    if (once) stub.addProperty("once", true);
    if (recordResponse != null) stub.addProperty("recordResponse", recordResponse);
    if (priority != 0) stub.addProperty("priority", priority);
    var reply = new JsonObject();
    reply.addProperty("kind", kind);
    fields.entrySet().forEach(e -> reply.add(e.getKey(), e.getValue()));
    complete(reply);
    stub.add("reply", reply);
    var json = Json.GSON.toJson(stub);
    // a reply the client rejects leaves the builder unfinished; one the server rejects does not
    server.untrack(this);
    return server.register(json);
  }
}
