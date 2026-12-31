package dev.mokksy.client;

import com.google.gson.JsonObject;
import java.util.Objects;

/** A body condition, for example {@code body("/total", Match.near(9.99))}. */
public final class Match {
  private final JsonObject condition;

  private Match(JsonObject condition) {
    this.condition = condition;
  }

  /** Matches a value containing the given text. */
  public static Match contains(String text) {
    var condition = new JsonObject();
    condition.addProperty("contains", Objects.requireNonNull(text));
    return new Match(condition);
  }

  /** Matches the entire string against a regular expression. */
  public static Match matches(String regex) {
    var condition = new JsonObject();
    condition.addProperty("matches", Objects.requireNonNull(regex));
    return new Match(condition);
  }

  /** Matches a number within the default tolerance of 1e-6. */
  public static Match near(double value) {
    return near(value, 1e-6);
  }

  /** Matches a number within the given non-negative tolerance. */
  public static Match near(double value, double epsilon) {
    if (!Double.isFinite(value) || !Double.isFinite(epsilon) || epsilon < 0) {
      throw new IllegalArgumentException("near needs a finite number and an epsilon >= 0");
    }
    var condition = new JsonObject();
    condition.addProperty("near", value);
    if (epsilon != 1e-6) condition.addProperty("epsilon", epsilon);
    return new Match(condition);
  }

  static JsonObject matcher(String path, Object value) {
    var result = new JsonObject();
    result.addProperty("path", Objects.requireNonNull(path));
    if (value instanceof Match match) {
      match.condition.entrySet().forEach(entry -> result.add(entry.getKey(), entry.getValue()));
    } else {
      if (value == null) throw new IllegalArgumentException("JSON null cannot be matched");
      var element = Json.GSON.toJsonTree(value);
      if (element.isJsonNull()) throw new IllegalArgumentException("JSON null cannot be matched");
      result.add("equals", element);
    }
    return result;
  }
}
