package dev.mokksy.client;

import java.util.function.Consumer;

/**
 * Answers WebSocket messages: the matchers see the handshake's path and headers, with the message as body. A message
 * has no HTTP response, so to refuse one script a {@code close}. Messaging is experimental.
 *
 * <pre>{@code
 * mokksy.webSocket("/realtime").onMessage()
 *     .body("/type", "ping")
 *     .reply(new StreamScript().send("{\\"type\\":\\"pong\\"}"));
 * }</pre>
 */
public final class WebSocketMessageStub extends Stub<WebSocketMessageStub> {
  WebSocketMessageStub(MokksyClient server, String path) {
    super(server, "GET", path);
  }

  /** Registers the script that answers a matching message. */
  public RegisteredStub reply(EndedScript script) {
    return reply(script, options -> {});
  }

  /** As {@link #reply(EndedScript)}, with options. */
  public RegisteredStub reply(EndedScript script, Consumer<? super ReplyOptions> configure) {
    var fields = options(configure);
    script.steps.addTo(fields, "steps");
    return answer("websocketMessage", fields, Route.SAME);
  }
}
