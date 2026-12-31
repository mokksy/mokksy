package dev.mokksy.client.ollama;

import dev.mokksy.client.MokksyClient;

/** Ollama endpoints; obtain with {@link MokksyClient#ollama()}. */
public final class Ollama {
  private final MokksyClient server;

  /** Use {@link MokksyClient#ollama()}. */
  public Ollama(MokksyClient server) {
    this.server = server;
  }

  public OllamaChatStub chat() { return new OllamaChatStub(server); }
  public OllamaGenerateStub generate() { return new OllamaGenerateStub(server); }
  public OllamaEmbedStub embed() { return new OllamaEmbedStub(server); }
}
