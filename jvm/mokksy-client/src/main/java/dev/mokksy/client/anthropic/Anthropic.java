package dev.mokksy.client.anthropic;

import dev.mokksy.client.MokksyServer;

/** Anthropic endpoints; obtain with {@link MokksyServer#anthropic()}. */
public final class Anthropic {
  private final MokksyServer server;

  public Anthropic(MokksyServer server) {
    this.server = server;
  }

  public AnthropicMessagesStub messages() { return new AnthropicMessagesStub(server); }
}
