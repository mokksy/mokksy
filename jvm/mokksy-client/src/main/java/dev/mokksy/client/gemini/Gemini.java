package dev.mokksy.client.gemini;

import dev.mokksy.client.MokksyServer;

/** Gemini endpoints at concrete routes, see {@link GeminiStub#vertexPath}; obtain with {@link MokksyServer#gemini()}. */
public final class Gemini {
  private final MokksyServer server;

  public Gemini(MokksyServer server) {
    this.server = server;
  }

  /** {@code generateContent} stub at the given route. */
  public GeminiStub generate(String path) { return new GeminiStub(server, path); }

  /** {@code streamGenerateContent} stub (SSE) at the given route. */
  public GeminiStub stream(String path) { return new GeminiStub(server, path); }
}
