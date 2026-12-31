package dev.mokksy.client.openai;

import dev.mokksy.client.MokksyClient;

/** OpenAI endpoints; obtain with {@link MokksyClient#openai()}. */
public final class OpenAi {
  private final MokksyClient server;

  /** Use {@link MokksyClient#openai()}. */
  public OpenAi(MokksyClient server) {
    this.server = server;
  }

  public OpenaiChatStub chat() { return new OpenaiChatStub(server); }
  public ResponsesStub responses() { return new ResponsesStub(server); }
  public EmbeddingsStub embeddings() { return new EmbeddingsStub(server); }
  public ModerationStub moderations() { return new ModerationStub(server); }
}
