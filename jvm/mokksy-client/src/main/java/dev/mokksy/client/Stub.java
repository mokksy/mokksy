package dev.mokksy.client;

import com.google.gson.JsonObject;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

/**
 * Base fluent builder for an HTTP stub. Subclasses add provider-specific matchers and a terminal
 * {@code reply*} that calls {@link #send}. {@code jsonPath} is a JSON pointer extended with {@code *}
 * and {@code [key=value]} filters, {@code **} (the value and all its descendants) and {@code {a,b}} (either key),
 * e.g. {@code /messages/[role=user]/content}.
 *
 * <p>Builders are immutable: every method that returns the builder returns a changed copy, so one can be reused.
 *
 * <pre>{@code
 * var chat = mokksy.openai().chat().model("gpt-6-luna");
 * chat.once().replyError(429, "{}", "application/json");
 * chat.replyText("Hi"); // not once
 * }</pre>
 */
public abstract class Stub<S extends Stub<S>> implements Cloneable {
  private final MokksyServer server;
  private final String method;
  private final String path;
  private List<String> matchers = List.of();
  private List<String> headers = List.of();
  private List<String> bodyContains = List.of();
  private Boolean recordResponse;
  private boolean once;
  private Duration delay = Duration.ZERO;
  private List<String> toolCalls = List.of();
  Map<String, String> replyHeaders = Map.of();

  protected Stub(MokksyServer server, String path) {
    this(server, "POST", path);
  }

  protected Stub(MokksyServer server, String method, String path) {
    this.method = method;
    this.server = server;
    this.path = path;
  }

  @SuppressWarnings("unchecked")
  protected final S self() {
    return (S) this;
  }

  /**
   * A shallow copy of this builder, of the same class: a builder method changes the copy and returns it. Replace a
   * collection field of the copy, see {@link #append}; never mutate it.
   */
  @SuppressWarnings("unchecked")
  protected final S copy() {
    try {
      return (S) clone();
    } catch (CloneNotSupportedException e) {
      throw new AssertionError(e);
    }
  }

  /** {@code list} followed by {@code item}, as a new list. */
  protected static List<String> append(List<String> list, String item) {
    var copy = new ArrayList<>(list);
    copy.add(item);
    return copy;
  }

  final S withReplyHeader(String name, String value) {
    Stub<S> next = copy();
    var merged = new LinkedHashMap<>(replyHeaders);
    merged.put(name, value);
    next.replyHeaders = merged;
    return next.self();
  }

  private S withMatcher(String matcher) {
    Stub<S> next = copy();
    next.matchers = append(matchers, matcher);
    return next.self();
  }

  /** Quotes {@code s} as a JSON string literal. */
  protected static String json(String s) {
    return Json.str(s);
  }

  /** JSON array of string literals. */
  protected static String json(List<String> values) {
    return values.stream().map(Json::str).collect(Collectors.joining(",", "[", "]"));
  }

  /** JSON array of number rows, e.g. embedding vectors. */
  protected static String json(float[][] rows) {
    return Arrays.stream(rows)
        .map(v -> IntStream.range(0, v.length).mapToObj(i -> String.valueOf(v[i]))
            .collect(Collectors.joining(",", "[", "]")))
        .collect(Collectors.joining(",", "[", "]"));
  }

  /** Requires the value at {@code jsonPath} to equal the given JSON literal (e.g. {@code "\"gpt-6-luna\""}, {@code "0.5"}). */
  public S matchEquals(String jsonPath, String jsonLiteral) {
    return withMatcher(Json.matcher(jsonPath, "equals", jsonLiteral));
  }

  /** Requires the number at {@code jsonPath} to be within 1e-6 of {@code value} (clients that send 32-bit floats). */
  public S matchNear(String jsonPath, double value) {
    return withMatcher(Json.matcher(jsonPath, "near", Double.toString(value)));
  }

  /** Requires the (stringified) value at {@code jsonPath} to contain {@code text}. */
  public S matchContains(String jsonPath, String text) {
    return withMatcher(Json.matcher(jsonPath, "contains", Json.str(text)));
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
    next.headers = append(headers, Json.str(name) + ":" + Json.str(value));
    return next.self();
  }

  /** Requires the raw, unescaped request body text to contain {@code text}; JSON escapes such as {@code \n} are not decoded. */
  public S bodyContains(String text) {
    Stub<S> next = copy();
    next.bodyContains = append(bodyContains, Json.str(text));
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
   * mokksy.stub(HttpStub.Method.GET, "/weather").recordResponse(true).reply("sunny");
   * mokksy.awaitEvent(EventQuery.response().path("/weather")).body(); // "sunny"
   * }</pre>
   */
  public S recordResponse(boolean recordResponse) {
    Stub<S> next = copy();
    next.recordResponse = recordResponse;
    return next.self();
  }

  public S delay(Duration delay) {
    Stub<S> next = copy();
    next.delay = delay;
    return next.self();
  }

  /** Replies with a raw HTTP response (error simulation). */
  public RegisteredStub replyError(int status, String body, String contentType) {
    return raw(status, body, contentType, Map.of());
  }

  final RegisteredStub raw(int status, String body, String contentType, Map<String, String> headers) {
    var merged = new LinkedHashMap<>(replyHeaders);
    merged.putAll(headers);
    return send("raw", rawFields(status, body, contentType, merged));
  }

  /** The {@code raw} reply members; {@code status} and {@code contentType} are left out at their defaults (200, JSON). */
  protected static String rawFields(int status, String body, String contentType, Map<String, String> headers) {
    return (status == 200 ? "" : "\"status\":" + status + ",") + "\"body\":" + Json.str(body)
        + ("application/json".equals(contentType) ? "" : ",\"contentType\":" + Json.str(contentType))
        + headersField(headers);
  }

  /** {@code ,"headers":{...}}, or nothing without headers. */
  static String headersField(Map<String, String> headers) {
    var object = new JsonObject();
    headers.forEach(object::addProperty);
    return headers.isEmpty() ? "" : ",\"headers\":" + object;
  }

  /** {@code ,"chunkDelayMs":n}, or nothing for no delay. */
  protected static String chunkDelayField(Duration chunkDelay) {
    return chunkDelay.toMillis() != 0 ? ",\"chunkDelayMs\":" + chunkDelay.toMillis() : "";
  }

  /** Backs {@link ChatApi#toolCall(String, String, String)}. */
  protected final S addToolCall(String name, String argumentsJson, String id) {
    Stub<S> next = copy();
    next.toolCalls = append(toolCalls, "{\"name\":" + Json.str(name) + ",\"arguments\":" + argumentsJson
        + (id == null ? "" : ",\"id\":" + Json.str(id)) + "}");
    return next.self();
  }

  /** {@code ,"toolCalls":[...]}, or nothing without calls. */
  protected final String toolCallsField() {
    return toolCalls.isEmpty() ? "" : ",\"toolCalls\":[" + String.join(",", toolCalls) + "]";
  }

  protected final void requireToolCalls() {
    if (toolCalls.isEmpty()) throw new IllegalStateException("call toolCall(...) before replyToolCalls()");
  }

  /** An always-true condition: specificity ranks above priority, so it offsets a reply's {@code stream} condition. */
  protected static final String ANY_POST = "{\"path\":\"method\",\"equals\":\"POST\"}";

  /** Registers the stub; {@code fieldsJson} are extra members of the {@code respond} object. */
  protected final RegisteredStub send(String kind, String fieldsJson) {
    return send(kind, fieldsJson, "", 0, List.of());
  }

  /** As {@link #send(String, String)}, with {@code pathSuffix} appended to the route and the given match {@code priority}. */
  protected final RegisteredStub send(String kind, String fieldsJson, String pathSuffix, int priority) {
    return send(kind, fieldsJson, pathSuffix, priority, List.of());
  }

  /** As above, with {@code extraMatchers} (JSON objects) appended after the matchers of the caller. */
  protected final RegisteredStub send(String kind, String fieldsJson, String pathSuffix, int priority,
      List<String> extraMatchers) {
    // a suffix that is a group, such as {@code :(a|b)}, is a regex; the path before it is matched literally
    var regex = pathSuffix.startsWith(":(");
    var all = new ArrayList<>(matchers);
    all.addAll(extraMatchers);
    var stub = new StringBuilder("{\"method\":").append(Json.str(method)).append(",\"path\":")
        .append(Json.str((regex ? path.replaceAll("[.*+?^${}()|\\[\\]\\\\]", "\\\\$0") : path) + pathSuffix));
    if (regex) stub.append(",\"pathIsRegex\":true");
    if (!headers.isEmpty()) stub.append(",\"headers\":{").append(String.join(",", headers)).append('}');
    if (!bodyContains.isEmpty()) stub.append(",\"bodyContains\":[").append(String.join(",", bodyContains)).append(']');
    if (!all.isEmpty()) stub.append(",\"match\":[").append(String.join(",", all)).append(']');
    if (once) stub.append(",\"once\":true");
    if (recordResponse != null) stub.append(",\"recordResponse\":").append(recordResponse);
    if (priority != 0) stub.append(",\"priority\":").append(priority);
    stub.append(",\"respond\":{\"kind\":").append(Json.str(kind));
    if (delay.toMillis() != 0) stub.append(",\"delayMs\":").append(delay.toMillis());
    if (!fieldsJson.isEmpty()) stub.append(fieldsJson.startsWith(",") ? "" : ",").append(fieldsJson);
    return server.register(stub.append("}}").toString());
  }
}
