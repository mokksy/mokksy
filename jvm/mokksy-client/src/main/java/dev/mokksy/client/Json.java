package dev.mokksy.client;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import com.google.gson.Strictness;
import java.time.Duration;
import java.util.Objects;

final class Json {
  /** Strict: rejects the numbers JSON has no form for. */
  static final Gson GSON = new GsonBuilder().serializeNulls().setStrictness(Strictness.STRICT).create();
  private Json() {}

  /** Quotes a string as a JSON string literal. */
  static String str(String s) {
    return GSON.toJson(Objects.requireNonNull(s));
  }

  /** The text of a member; empty if it is missing or null. */
  static String text(JsonObject object, String name) {
    var value = object.get(name);
    return value == null || value.isJsonNull() ? "" : value.getAsString();
  }

  /** The milliseconds of a duration the server can take. */
  static long millis(Duration value, String name) {
    Objects.requireNonNull(value, name);
    if (value.isNegative() || value.getNano() % 1_000_000 != 0) {
      throw new IllegalArgumentException(name + " must be a non-negative whole number of milliseconds");
    }
    try {
      return value.toMillis();
    } catch (ArithmeticException e) {
      throw new IllegalArgumentException(name + " is too large", e);
    }
  }

  /** Sets {@code name} to the duration in milliseconds; a zero one is left out. */
  static void putMillis(JsonObject object, String name, Duration value) {
    var millis = millis(value, name);
    if (millis == 0) object.remove(name);
    else object.addProperty(name, millis);
  }
}
