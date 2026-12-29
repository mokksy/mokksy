package dev.mokksy.client;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.ToNumberPolicy;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * A request in the server's journal, as returned by {@link MokksyServer#requests()},
 * {@link MokksyServer#unmatchedRequests()} and {@link RegisteredStub#requests()}.
 *
 * <pre>{@code
 * var request = weather.requests().get(0);
 * request.body("/model");                              // "gpt-6-luna"
 * request.body("/messages/0/content");                 // "weather in Tallinn"
 * request.body(Map.class);                             // the whole body as a Map
 * request.body("/messages", Message[].class);          // part of it as your own type
 * }</pre>
 *
 * <p>{@code body} reads an <a href="https://www.rfc-editor.org/rfc/rfc6901">RFC 6901</a> JSON pointer. It gives
 * {@code null} for a missing value, JSON null and a request without a body. Conversion to a type follows Gson's
 * rules, with no custom adapters: for example, an unknown enum constant gives {@code null}.
 */
public final class RecordedRequest {
  // LONG_OR_DOUBLE keeps JSON integers in a Map as Long instead of Double
  private static final Gson GSON = new GsonBuilder().setObjectToNumberStrategy(ToNumberPolicy.LONG_OR_DOUBLE).create();
  private static final Pattern BAD_ESCAPE = Pattern.compile("~(?![01])");
  private static final Pattern ARRAY_INDEX = Pattern.compile("0|[1-9][0-9]*");

  private final String method;
  private final String path;
  private final Map<String, String> headers;
  private final String query;
  private final String scope;
  private final String matchedStub;
  private final ClosestStub closestStub;
  private final long receivedAtMs;
  private final JsonElement body;
  private final String bodyText;
  private final String bodyBase64;
  private final Boolean binary;

  RecordedRequest(JsonObject wire) {
    this.method = wire.get("method").getAsString();
    this.path = wire.get("path").getAsString();
    var headers = new LinkedHashMap<String, String>();
    var wireHeaders = wire.get("headers");
    if (wireHeaders != null && wireHeaders.isJsonObject()) {
      wireHeaders.getAsJsonObject().entrySet().forEach(e -> headers.put(e.getKey(), e.getValue().getAsString()));
    }
    this.headers = Collections.unmodifiableMap(headers);
    this.query = string(wire, "query");
    this.scope = string(wire, "scope");
    this.matchedStub = string(wire, "matchedStub");
    var closest = wire.get("closestStub");
    if (closest != null && closest.isJsonObject()) {
      var c = closest.getAsJsonObject();
      var failed = new ArrayList<String>();
      var wireFailed = c.get("failed");
      if (wireFailed != null && wireFailed.isJsonArray()) {
        wireFailed.getAsJsonArray().forEach(f -> failed.add(f.getAsString()));
      }
      this.closestStub = new ClosestStub(c.get("id").getAsString(), string(c, "name"), failed);
    } else {
      this.closestStub = null;
    }
    this.receivedAtMs = wire.get("receivedAtMs").getAsLong();
    this.body = wire.get("body");
    this.bodyText = string(wire, "bodyText");
    this.bodyBase64 = string(wire, "bodyBase64");
    var binary = wire.get("binary");
    this.binary = binary == null || binary.isJsonNull() ? null : binary.getAsBoolean();
  }

  /** Parses a journal answer of the server, a JSON array of entries. */
  static List<RecordedRequest> listOf(String journalJson) {
    var entries = new ArrayList<RecordedRequest>();
    JsonParser.parseString(journalJson).getAsJsonArray().forEach(e -> entries.add(new RecordedRequest(e.getAsJsonObject())));
    return List.copyOf(entries);
  }

  private static String string(JsonObject o, String key) {
    var v = o.get(key);
    return v == null || v.isJsonNull() ? null : v.getAsString();
  }

  public String method() {
    return method;
  }

  public String path() {
    return path;
  }

  /** The request headers by name. */
  public Map<String, String> headers() {
    return headers;
  }

  /** The query string without {@code ?}; {@code null} if the request had none. */
  public String query() {
    return query;
  }

  /** The scope the request was sent to; {@code null} for the whole server. */
  public String scope() {
    return scope;
  }

  /** Id of the stub that served the request; {@code null} if none did. */
  public String matchedStub() {
    return matchedStub;
  }

  /** For an unmatched request, the stub that came closest; {@code null} if none met any condition. */
  public ClosestStub closestStub() {
    return closestStub;
  }

  /** When the server received the request, in milliseconds since the Unix epoch. */
  public long receivedAtMs() {
    return receivedAtMs;
  }

  /** The whole body: the content of a JSON string, or the JSON text of any other value. */
  public String body() {
    return text(body);
  }

  /** Whether a WebSocket message was a binary frame rather than a text one; {@code null} for anything else. */
  public Boolean binary() {
    return binary;
  }

  /** The body exactly as received, also a binary WebSocket message; empty without a body. */
  public byte[] bodyBytes() {
    if (bodyBase64 != null) return Base64.getDecoder().decode(bodyBase64);
    return bodyText == null ? new byte[0] : bodyText.getBytes(StandardCharsets.UTF_8);
  }

  /**
   * The whole body converted to {@code type}, such as {@code body(Map.class)} or {@code body(ChatRequest.class)}.
   *
   * @throws IllegalArgumentException if the body does not fit {@code type}, such as {@code 1.5} as {@code Integer},
   *     or if the constructor of {@code type} throws
   */
  public <T> T body(Class<T> type) {
    return convert(body, type);
  }

  /**
   * The body value at an RFC 6901 JSON pointer, such as {@code body("/model")}, as {@link #body()} gives it;
   * {@code null} for a missing path, an invalid escape or an invalid array index.
   *
   * @throws IllegalArgumentException for a nonempty pointer without a leading {@code /}
   */
  public String body(String pointer) {
    return text(at(pointer));
  }

  /**
   * The body value at an RFC 6901 JSON pointer converted to {@code type}, such as
   * {@code body("/messages", Message[].class)}; {@code null} if absent.
   *
   * @throws IllegalArgumentException for a nonempty pointer without a leading {@code /}, if the value does not fit
   *     {@code type}, or if the constructor of {@code type} throws
   */
  public <T> T body(String pointer, Class<T> type) {
    return convert(at(pointer), type);
  }

  private JsonElement at(String pointer) {
    if (pointer == null || pointer.isEmpty()) return body;
    if (!pointer.startsWith("/")) throw new IllegalArgumentException("Not a JSON pointer: \"" + pointer + "\"");
    var value = body;
    for (var token : pointer.substring(1).split("/", -1)) {
      if (BAD_ESCAPE.matcher(token).find()) return null;
      var key = token.replace("~1", "/").replace("~0", "~");
      if (value instanceof JsonArray array) {
        if (!ARRAY_INDEX.matcher(key).matches() || key.length() > 9 || Integer.parseInt(key) >= array.size()) return null;
        value = array.get(Integer.parseInt(key));
      } else if (value instanceof JsonObject object && object.has(key)) {
        value = object.get(key);
      } else {
        return null;
      }
    }
    return value;
  }

  private static String text(JsonElement value) {
    if (value == null || value.isJsonNull()) return null;
    if (value.isJsonPrimitive() && value.getAsJsonPrimitive().isString()) return value.getAsString();
    return value.toString();
  }

  private static <T> T convert(JsonElement value, Class<T> type) {
    if (type == String.class) return type.cast(text(value));
    if (value == null || value.isJsonNull()) return null;
    try {
      // from text: converting the JsonElement would silently turn 1.5 into the Integer 1
      return GSON.fromJson(value.toString(), type);
    } catch (RuntimeException e) { // Gson also throws a bare RuntimeException when a constructor throws
      throw new IllegalArgumentException("Cannot read " + value + " as " + type.getName() + ": " + e.getMessage(), e);
    }
  }

  @Override
  public String toString() {
    return method + " " + path + (query == null || query.isEmpty() ? "" : "?" + query);
  }

  /** One {@code METHOD path} line per request, each followed by the conditions its closest stub failed. */
  static String describeMisses(List<RecordedRequest> requests) {
    var lines = new ArrayList<String>();
    for (var r : requests) {
      // a message is told apart by its text, not by the handshake's method and path
      lines.add("  " + r + (r.binary == null ? "" : " " + excerpt(r.bodyText)));
      if (r.closestStub != null) r.closestStub.failed().forEach(f -> lines.add("    - " + f));
    }
    return String.join("\n", lines);
  }

  private static String excerpt(String text) {
    if (text == null) return "<binary>";
    return text.length() <= 200 ? text : text.substring(0, 200) + "…";
  }
}
