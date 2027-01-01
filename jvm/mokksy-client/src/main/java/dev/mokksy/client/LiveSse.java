package dev.mokksy.client;

import java.util.function.Consumer;

/** An open SSE connection: a {@link LiveStream} that also takes event fields and comments. */
public final class LiveSse extends LiveStream {
  LiveSse(MokksyClient server, String id) {
    super(server, id);
  }

  @Override
  public LiveSse send(Object data) {
    super.send(data);
    return this;
  }

  /** Sends an event with its name, ID or retry time. */
  public LiveSse send(Object data, Consumer<? super SseEvent> configure) {
    command(SseEvent.apply(Steps.action("send", data), configure));
    return this;
  }

  @Override
  public LiveSse sendRaw(String data) {
    super.sendRaw(data);
    return this;
  }

  @Override
  public LiveSse sendRaw(byte[] data) {
    super.sendRaw(data);
    return this;
  }

  @Override
  public LiveSse error(String message) {
    super.error(message);
    return this;
  }

  /** As {@link #error(String)}, with the event's name, ID or retry time. */
  public LiveSse error(String message, Consumer<? super SseEvent> configure) {
    command(SseEvent.apply(Steps.action("error", (Object) message), configure));
    return this;
  }

  /** Writes {@code text} as comment lines, such as a keep-alive. */
  public LiveSse comment(String text) {
    command(Steps.action("comment", (Object) text));
    return this;
  }
}
