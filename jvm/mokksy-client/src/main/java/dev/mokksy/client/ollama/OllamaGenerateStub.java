package dev.mokksy.client.ollama;

import dev.mokksy.client.MokksyServer;

/** Ollama {@code /api/generate} stub. */
public final class OllamaGenerateStub extends OllamaStub<OllamaGenerateStub> {
  OllamaGenerateStub(MokksyServer server) {
    super(server, "/api/generate", "ollama.generate");
  }

  public OllamaGenerateStub promptContains(String text) { return matchContains("/prompt", text); }
  public OllamaGenerateStub systemContains(String text) { return matchContains("/system", text); }
}
