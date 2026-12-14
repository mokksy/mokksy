package dev.mokksy.openai;

import dev.mokksy.MokksyServer;
import dev.mokksy.RegisteredStub;
import dev.mokksy.Stub;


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
