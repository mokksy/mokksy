package dev.mokksy.client.ollama;

import dev.mokksy.client.MokksyServer;
import dev.mokksy.client.RegisteredStub;
import dev.mokksy.client.Stub;

/** Ollama {@code /api/embed} stub. */
public final class OllamaEmbedStub extends Stub<OllamaEmbedStub> {
  OllamaEmbedStub(MokksyServer server) {
    super(server, "/api/embed");
  }

  public OllamaEmbedStub model(String v) { return matchEquals("/model", json(v)); }
  public OllamaEmbedStub inputContains(String text) { return matchContains("/input", text); }

  public RegisteredStub replyEmbeddings(float[]... vectors) {
    return send("ollama.embed", "\"embeddings\":" + json(vectors));
  }
}
