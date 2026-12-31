package dev.mokksy.client;

import com.google.gson.JsonObject;
import java.util.Locale;
import java.util.Objects;
import java.util.function.Consumer;

/** Streaming stub for any POST endpoint: a {@link StreamScript} or a {@link LiveStream} driven from the test. */
public final class StreamStub extends PlainStub<StreamStub> {
  /** Wire framing of the chunks. */
  public enum Framing { SSE, NDJSON, RAW }

  private Framing framing = Framing.SSE;

  StreamStub(MokksyClient server, String path) {
    super(server, "POST", path);
  }

  /** How the data of the steps is framed; SSE by default. */
  public StreamStub framing(Framing framing) {
    var next = copy();
    next.framing = Objects.requireNonNull(framing);
    return next;
  }

  /** Replies with the steps of the script. */
  public RegisteredStub replyScript(EndedScript script) {
    return replyScript(script, options -> {});
  }

  /** As {@link #replyScript(EndedScript)}, with options. */
  public RegisteredStub replyScript(EndedScript script, Consumer<? super ReplyOptions> configure) {
    var fields = framed(options(configure));
    script.addTo(fields, "steps");
    return answer("stream", fields, Route.SAME);
  }

  /** Holds the connection open; call {@link MokksyClient#awaitLiveStream} once the client has connected. */
  public RegisteredStub replyLive() {
    return replyLive(options -> {});
  }

  /** As {@link #replyLive()}, with options. */
  public RegisteredStub replyLive(Consumer<? super ReplyOptions> configure) {
    return answer("live", framed(options(configure)), Route.SAME);
  }

  private JsonObject framed(JsonObject fields) {
    if (framing != Framing.SSE) fields.addProperty("framing", framing.name().toLowerCase(Locale.ROOT));
    return fields;
  }
}
