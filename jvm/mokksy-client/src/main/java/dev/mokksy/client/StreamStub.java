package dev.mokksy.client;

/** Streaming stub for any POST endpoint: a {@link StreamScript} or a {@link LiveStream} driven from the test. */
public final class StreamStub extends Stub<StreamStub> {
  /** Wire framing of the chunks. */
  public enum Framing { SSE, NDJSON, RAW }

  private Framing framing = Framing.SSE;

  StreamStub(MokksyServer server, String path) {
    super(server, path);
  }

  public StreamStub framing(Framing framing) {
    var next = copy();
    next.framing = framing;
    return next;
  }

  public RegisteredStub replyScript(StreamScript script) {
    return send("stream", (framing == Framing.SSE ? "" : "\"framing\":\"" + framing.name().toLowerCase() + "\",") + "\"steps\":" + script.stepsJson());
  }

  /** Holds the connection open; call {@link MokksyServer#awaitLiveStream(String, java.time.Duration)} once the client has connected. */
  public RegisteredStub replyLive() {
    return send("live", framing == Framing.SSE ? "" : "\"framing\":\"" + framing.name().toLowerCase() + "\"");
  }
}
