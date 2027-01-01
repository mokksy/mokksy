package dev.mokksy.client;

import com.google.gson.JsonObject;
import java.util.Locale;
import java.util.Objects;

/** Streaming stub for any POST endpoint, with NDJSON or raw framing; see {@link SseStub} for server-sent events. */
public final class StreamStub extends StreamingStub<StreamStub, EndedScript, LiveStream> {
  /** Wire framing of the chunks. */
  public enum Framing { NDJSON, RAW }

  private Framing framing = Framing.RAW;

  StreamStub(MokksyClient server, String path) {
    super(server, "POST", path);
  }

  /** How the data of the steps is framed; raw by default. */
  public StreamStub framing(Framing framing) {
    var next = copy();
    next.framing = Objects.requireNonNull(framing);
    return next;
  }

  @Override
  String scriptKind() {
    return "stream";
  }

  @Override
  String liveKind() {
    return "live";
  }

  @Override
  Steps steps(EndedScript script) {
    return script.steps;
  }

  @Override
  LiveStream connection(MokksyClient server, String id) {
    return new LiveStream(server, id);
  }

  @Override
  JsonObject framed(JsonObject fields) {
    if (framing != Framing.RAW) {
      fields.addProperty("framing", framing.name().toLowerCase(Locale.ROOT));
    }
    return fields;
  }
}
