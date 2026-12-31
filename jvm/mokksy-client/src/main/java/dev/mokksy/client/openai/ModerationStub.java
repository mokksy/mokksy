package dev.mokksy.client.openai;

import com.google.gson.JsonArray;
import dev.mokksy.client.ModelInputStub;
import dev.mokksy.client.MokksyClient;
import dev.mokksy.client.ProviderStub.ErrorOptions;
import dev.mokksy.client.RegisteredStub;
import dev.mokksy.client.ReplyFields;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.function.Consumer;

/** OpenAI {@code /v1/moderations} stubs. */
public final class ModerationStub extends ModelInputStub<ModerationStub, ErrorOptions> {
  ModerationStub(MokksyClient server) {
    super(server, "/v1/moderations", "openai", TYPED);
  }

  /** A moderation result; the categories given are reported, the rest are not. */
  public static final class Reply extends ReplyFields<Reply> {
    private Reply() {}

    /** Sets whether the input is flagged. */
    public Reply flagged(boolean value) {
      return set("flagged", value);
    }

    /** Adds a category with its score and the input types it applies to. */
    public Reply category(String name, double score, String... inputTypes) {
      if (!Double.isFinite(score)) throw new IllegalArgumentException("score must be finite");
      var category = new LinkedHashMap<String, Object>(Map.of("name", Objects.requireNonNull(name), "score", score));
      if (inputTypes.length > 0) category.put("inputTypes", List.of(inputTypes));
      return add("categories", category);
    }
  }

  /** Registers the moderation result. */
  public RegisteredStub reply(Consumer<? super Reply> configure) {
    var fields = configured(new Reply(), configure);
    if (!fields.has("flagged") && !fields.has("categories")) {
      throw new IllegalArgumentException("Reply needs a flag or category");
    }
    if (fields.has("flagged") && !fields.get("flagged").getAsBoolean()) fields.remove("flagged");
    if (!fields.has("categories")) fields.add("categories", new JsonArray());
    return answer("openai.moderation", fields, Route.SAME);
  }
}
