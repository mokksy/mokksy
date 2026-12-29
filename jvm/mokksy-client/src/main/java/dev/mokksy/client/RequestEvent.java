package dev.mokksy.client;

import com.google.gson.JsonObject;

/** A {@code request} the server received, or a {@code webhook} it is about to send. */
public final class RequestEvent extends Event {
  RequestEvent(JsonObject wire) {
    super(wire);
  }

  @Override
  public RecordedRequest request() {
    return data;
  }
}
