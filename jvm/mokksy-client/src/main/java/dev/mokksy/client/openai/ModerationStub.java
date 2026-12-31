package dev.mokksy.client.openai;

import dev.mokksy.client.MokksyServer;
import dev.mokksy.client.RegisteredStub;
import dev.mokksy.client.Stub;

import java.util.List;

/** OpenAI {@code /v1/moderations} stubs. */
public final class ModerationStub extends Stub<ModerationStub> {
  private List<String> categories = List.of();

  ModerationStub(MokksyServer server) {
    super(server, "/v1/moderations");
  }

  public ModerationStub model(String v) { return matchEquals("/model", json(v)); }
  public ModerationStub inputContains(String text) { return matchContains("/input", text); }

  /** Marks a category as triggered with the given score and applied input types (e.g. "text", "image"). */
  public ModerationStub category(String name, double score, String... inputTypes) {
    var types = json(List.of(inputTypes));
    var next = copy();
    next.categories = append(categories, "{\"name\":" + json(name) + ",\"score\":" + score + ",\"inputTypes\":" + types + "}");
    return next;
  }

  public RegisteredStub replyFlagged(boolean flagged) {
    return send("openai.moderation", (flagged ? "\"flagged\":true," : "") + "\"categories\":[" + String.join(",", categories) + "]");
  }
}
