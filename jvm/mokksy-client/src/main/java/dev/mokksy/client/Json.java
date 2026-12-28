package dev.mokksy.client;

final class Json {
  private Json() {}

  /** One matcher object; {@code literal} is the JSON of the condition's value. */
  static String matcher(String jsonPath, String condition, String literal) {
    return "{\"path\":" + str(jsonPath) + ",\"" + condition + "\":" + literal + "}";
  }

  /** Quotes a string as a JSON string literal. */
  static String str(String s) {
    var sb = new StringBuilder("\"");
    for (char c : s.toCharArray()) {
      switch (c) {
        case '"' -> sb.append("\\\"");
        case '\\' -> sb.append("\\\\");
        default -> {
          if (c < 0x20) sb.append(String.format("\\u%04x", (int) c));
          else sb.append(c);
        }
      }
    }
    return sb.append('"').toString();
  }
}
