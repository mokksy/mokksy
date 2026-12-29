package dev.mokksy.client;

import com.google.gson.JsonObject;

/** A {@code webhookReply}: what a webhook got back, with {@link #status()} or {@link #error()}. */
public final class WebhookReplyEvent extends Event {
  WebhookReplyEvent(JsonObject wire) {
    super(wire);
  }

  /** The webhook as it was sent. */
  @Override
  public RecordedRequest request() {
    return data;
  }
}
