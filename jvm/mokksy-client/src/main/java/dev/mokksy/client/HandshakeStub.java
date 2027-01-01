package dev.mokksy.client;

import com.google.gson.JsonObject;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.function.Consumer;

/**
 * The handshake side of a WebSocket endpoint: the matchers select the handshake, {@code replyError} refuses it.
 *
 * @param <S> the builder itself
 */
public abstract sealed class HandshakeStub<S extends HandshakeStub<S>> extends PlainStub<S>
    permits WebSocketStub, WebSocketHandshakeStub {
  private Map<String, String> replyHeaders = Map.of();

  HandshakeStub(MokksyClient server, String path) {
    super(server, "GET", path);
  }

  /**
   * Adds a header to the handshake response, such as the subprotocol the client asked for. A message has no
   * handshake to answer, so the result has no {@code onMessage}.
   *
   * <pre>{@code
   * mokksy.webSocket("/realtime").replyHeader("Sec-WebSocket-Protocol", "realtime")
   *     .onOpen().reply(new StreamScript());
   * }</pre>
   */
  public WebSocketHandshakeStub replyHeader(String name, String value) {
    var headers = new LinkedHashMap<>(replyHeaders);
    headers.put(Objects.requireNonNull(name), Objects.requireNonNull(value));
    var next = new WebSocketHandshakeStub(server(), path());
    moveTo(next);
    ((HandshakeStub<?>) next).replyHeaders = headers;
    return next;
  }

  /** What to play once the connection is open. */
  public Open onOpen() {
    return new Open(this);
  }

  @Override
  void complete(JsonObject reply) {
    if (replyHeaders.isEmpty()) return;
    var headers = Json.GSON.toJsonTree(replyHeaders).getAsJsonObject();
    if (reply.has("headers")) reply.getAsJsonObject("headers").entrySet().forEach(e -> headers.add(e.getKey(), e.getValue()));
    reply.add("headers", headers);
  }

  /** The opening response of a connection. */
  public static final class Open {
    private final HandshakeStub<?> stub;

    private Open(HandshakeStub<?> stub) {
      this.stub = stub;
    }

    /** Registers the opening script; the connection stays open unless it closes or aborts. */
    public LiveStub<WebSocketConnection> reply(EndedScript script) {
      return reply(script, options -> {});
    }

    /** As {@link #reply(EndedScript)}, with options. */
    public LiveStub<WebSocketConnection> reply(EndedScript script, Consumer<? super ReplyOptions> configure) {
      var fields = options(configure);
      script.steps.addTo(fields, "open");
      var server = stub.server();
      return stub.answerLive("websocket", fields, id -> new WebSocketConnection(server, id));
    }
  }
}
