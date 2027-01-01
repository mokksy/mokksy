package dev.mokksy.client;

/**
 * A server-sent events endpoint. It matches any HTTP method, so it serves both {@code EventSource} and APIs that stream
 * over POST. It matches any method, so restrict it with a matcher, such as {@code header("accept", "text/event-stream")},
 * when the path also serves other requests.
 *
 * <pre>{@code
 * mokksy.sse("/events").replyScript(new SseScript().send("hi", e -> e.id("1")));
 * }</pre>
 */
public final class SseStub extends StreamingStub<SseStub, EndedSseScript, LiveSse> {
  SseStub(MokksyClient server, String path) {
    super(server, null, path);
  }

  @Override
  String scriptKind() {
    return "sse";
  }

  @Override
  String liveKind() {
    return "sse.live";
  }

  @Override
  Steps steps(EndedSseScript script) {
    return script.steps;
  }

  @Override
  LiveSse connection(MokksyClient server, String id) {
    return new LiveSse(server, id);
  }
}
