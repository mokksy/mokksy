package dev.mokksy.client;

import java.util.Map;

/** An HTTP endpoint, e.g. {@code server.stub(HttpStub.Method.GET, "/health").reply("ok")}. */
public final class HttpStub extends Stub<HttpStub> {
  /** HTTP methods supported by the fluent builder. */
  public enum Method { GET, POST, PUT, PATCH, DELETE, HEAD, OPTIONS }

  /** A final HTTP status that permits response content. */
  public record BodyStatus(int code) {
    public BodyStatus {
      if (code < 200 || code > 599 || code == 204 || code == 205 || code == 304) {
        throw new IllegalArgumentException("Status does not permit a response body: " + code);
      }
    }
  }

  HttpStub(MokksyServer server, Method method, String path) {
    super(server, method.name(), path);
  }

  /**
   * Adds a response header to the reply.
   *
   * <pre>{@code
   * mokksy.stub(HttpStub.Method.POST, "/items")
   *     .replyHeader("Location", "/items/42")
   *     .replyJson(201, "{\"id\":\"42\"}");
   * }</pre>
   */
  public HttpStub replyHeader(String name, String value) {
    replyHeaders.put(name, value);
    return this;
  }

  /** Registers an {@code application/json} response with a status that permits a body. */
  public RegisteredStub replyJson(int status, String body) {
    return reply(new BodyStatus(status), body, "application/json");
  }

  /** Registers a 200 text/plain response. */
  public RegisteredStub reply(String body) {
    return raw(200, body, "text/plain", Map.of());
  }

  /** Registers a status-only response. */
  public RegisteredStub reply(int status) {
    if (status < 200 || status > 599) throw new IllegalArgumentException("Expected a final HTTP status");
    return raw(status, "", "text/plain", Map.of());
  }

  /** Registers a response with the given HTTP status, body and media type. */
  public RegisteredStub reply(BodyStatus status, String body, String contentType) {
    return reply(status, body, contentType, Map.of());
  }

  /** Registers the response with additional response headers. */
  public RegisteredStub reply(BodyStatus status, String body, String contentType, Map<String, String> headers) {
    return raw(status.code(), body, contentType, headers);
  }
}
