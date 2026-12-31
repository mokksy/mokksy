package dev.mokksy.client.openai;

import dev.mokksy.client.EmbedStub;
import dev.mokksy.client.MokksyClient;
import dev.mokksy.client.ProviderStub.ErrorOptions;

/** OpenAI {@code /v1/embeddings} stubs. */
public final class EmbeddingsStub extends EmbedStub<EmbeddingsStub, ErrorOptions> {
  EmbeddingsStub(MokksyClient server) {
    super(server, "/v1/embeddings", "openai", "embeddings", TYPED);
  }
}
