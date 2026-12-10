package dev.mokksy.client.openai;

import dev.mokksy.client.MokksyServer;
import dev.mokksy.client.RegisteredStub;
import dev.mokksy.client.Stub;


/** OpenAI {@code /v1/embeddings} stubs. */
public final class EmbeddingsStub extends Stub<EmbeddingsStub> {
  EmbeddingsStub(MokksyServer server) {
    super(server, "/v1/embeddings");
  }

  public EmbeddingsStub model(String v) { return matchEquals("/model", json(v)); }
  public EmbeddingsStub inputContains(String text) { return matchContains("/input", text); }

  /** Replies with one embedding vector per row. */
  public RegisteredStub replyEmbeddings(float[]... vectors) {
    return send("openai.embeddings", "\"embeddings\":" + json(vectors));
  }
}
