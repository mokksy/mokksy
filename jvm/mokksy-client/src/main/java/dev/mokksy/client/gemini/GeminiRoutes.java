package dev.mokksy.client.gemini;


final class GeminiRoutes {
  private GeminiRoutes() {}

  private static String escape(String text) {
    return text.replaceAll("[.*+?^${}()|\\[\\]\\\\]", "\\\\$0");
  }

  /** The path of {@code verb} under {@code .../models/}, on any model unless one is given; {@code (a|b)} is a regex. */
  static boolean isRegex(String model, String verb) {
    return model == null || verb.startsWith("(");
  }

  static String path(String models, String model, String verb) {
    if (!isRegex(model, verb)) return models + model + ":" + verb;
    return escape(models) + (model == null ? "[^/:]+" : escape(model)) + ":" + verb;
  }
}
