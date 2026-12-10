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
