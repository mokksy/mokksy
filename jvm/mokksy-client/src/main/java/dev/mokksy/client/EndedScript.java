package dev.mokksy.client;

/** A stream script ready to register, with no further steps after closing or aborting. */
public sealed class EndedScript permits StreamScript {
  final Steps steps;

  EndedScript(Steps steps) {
    this.steps = steps;
  }
}
