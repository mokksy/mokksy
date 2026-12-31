package dev.mokksy.client;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.time.Duration;
import java.util.List;

/** A stream script ready to register, with no further steps after closing or aborting. */
public sealed class EndedScript permits StreamScript {
  final List<JsonObject> steps;
  final Duration chunkDelay;

  EndedScript(List<JsonObject> steps, Duration chunkDelay) {
    this.steps = List.copyOf(steps);
    this.chunkDelay = chunkDelay;
  }

  /** Puts the steps under {@code member} of a reply, with the pause between them. */
  final void addTo(JsonObject fields, String member) {
    var array = new JsonArray();
    steps.forEach(array::add);
    fields.add(member, array);
    Json.putMillis(fields, "chunkDelayMs", chunkDelay);
  }
}
