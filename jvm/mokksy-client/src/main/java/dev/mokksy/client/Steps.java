package dev.mokksy.client;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;

/** The steps of a script and the pause between them; immutable. */
record Steps(List<JsonObject> list, Duration chunkDelay) {
  Steps {
    list = List.copyOf(list);
  }

  static Steps empty(Duration chunkDelay) {
    Json.millis(chunkDelay, "chunkDelay");
    return new Steps(List.of(), chunkDelay);
  }

  static JsonObject action(String name) {
    var step = new JsonObject();
    step.addProperty("action", name);
    return step;
  }

  static JsonObject action(String name, Object data) {
    var step = action(name);
    step.add("data", Json.GSON.toJsonTree(data));
    return step;
  }

  static JsonObject action(String name, byte[] data) {
    var step = action(name);
    step.addProperty("dataBase64", Base64.getEncoder().encodeToString(data));
    return step;
  }

  Steps then(JsonObject step, Duration delay) {
    Json.putMillis(step, "delayMs", delay);
    var next = new ArrayList<>(list);
    next.add(step);
    return new Steps(next, chunkDelay);
  }

  /** Puts the steps under {@code member} of a reply, with the pause between them. */
  void addTo(JsonObject fields, String member) {
    var array = new JsonArray();
    list.forEach(array::add);
    fields.add(member, array);
    Json.putMillis(fields, "chunkDelayMs", chunkDelay);
  }
}
