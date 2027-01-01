package dev.mokksy.client;

/** An SSE script ready to register, with no further steps after aborting. */
public sealed class EndedSseScript permits SseScript {
  final Steps steps;

  EndedSseScript(Steps steps) {
    this.steps = steps;
  }
}
