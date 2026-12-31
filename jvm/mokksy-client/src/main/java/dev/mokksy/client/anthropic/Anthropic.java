package dev.mokksy.client.anthropic;

import dev.mokksy.client.MokksyClient;

/** Anthropic endpoints; obtain with {@link MokksyClient#anthropic()}. */
public final class Anthropic {
  private final MokksyClient server;

  /** Use {@link MokksyClient#anthropic()}. */
  public Anthropic(MokksyClient server) {
    this.server = server;
  }

  public AnthropicMessagesStub messages() { return new AnthropicMessagesStub(server); }
}
