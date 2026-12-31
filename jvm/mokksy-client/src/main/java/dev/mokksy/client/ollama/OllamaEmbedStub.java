package dev.mokksy.client.ollama;

import dev.mokksy.client.EmbedStub;
import dev.mokksy.client.MokksyClient;
import dev.mokksy.client.ProviderStub.OllamaError;

/** Ollama {@code /api/embed} stub. */
public final class OllamaEmbedStub extends EmbedStub<OllamaEmbedStub, OllamaError> {
  OllamaEmbedStub(MokksyClient server) {
    super(server, "/api/embed", "ollama", "embed", UNTYPED);
  }
}
