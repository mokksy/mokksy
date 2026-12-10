package dev.mokksy.client.openai;

import dev.mokksy.client.MokksyServer;

/** OpenAI endpoints; obtain with {@link MokksyServer#openai()}. */
public final class OpenAi {
  private final MokksyServer server;

  public OpenAi(MokksyServer server) {
    this.server = server;
  }

  public OpenaiChatStub chat() { return new OpenaiChatStub(server); }
  public ResponsesStub responses() { return new ResponsesStub(server); }
  public EmbeddingsStub embeddings() { return new EmbeddingsStub(server); }
  public ModerationStub moderation() { return new ModerationStub(server); }
}
