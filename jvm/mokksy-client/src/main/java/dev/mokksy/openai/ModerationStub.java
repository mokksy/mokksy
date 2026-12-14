package dev.mokksy.openai;

import dev.mokksy.MokksyServer;
import dev.mokksy.RegisteredStub;
import dev.mokksy.Stub;

import java.util.ArrayList;
import java.util.List;

/** OpenAI {@code /v1/moderations} stubs. */
public final class ModerationStub extends Stub<ModerationStub> {
  private final List<String> categories = new ArrayList<>();

  ModerationStub(MokksyServer server) {
    super(server, "/v1/moderations");
  }

  public ModerationStub model(String v) { return matchEquals("/model", json(v)); }
  public ModerationStub inputContains(String text) { return matchContains("/input", text); }

  /** Marks a category as triggered with the given score and applied input types (e.g. "text", "image"). */
  public ModerationStub category(String name, double score, String... inputTypes) {
    var types = json(java.util.List.of(inputTypes));
    categories.add("{\"name\":" + json(name) + ",\"score\":" + score + ",\"inputTypes\":" + types + "}");
    return this;
  }

  public RegisteredStub replyFlagged(boolean flagged) {
    return send("openai.moderation", (flagged ? "\"flagged\":true," : "") + "\"categories\":[" + String.join(",", categories) + "]");
  }
}
