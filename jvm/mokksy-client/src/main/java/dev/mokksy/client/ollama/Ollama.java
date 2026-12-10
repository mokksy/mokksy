package dev.mokksy.client.ollama;

import dev.mokksy.client.MokksyServer;

/** Ollama endpoints; obtain with {@link MokksyServer#ollama()}. */
public final class Ollama {
  private final MokksyServer server;

  public Ollama(MokksyServer server) {
    this.server = server;
  }

  public OllamaChatStub chat() { return new OllamaChatStub(server); }
  public OllamaGenerateStub generate() { return new OllamaGenerateStub(server); }
  public OllamaEmbedStub embed() { return new OllamaEmbedStub(server); }
}
