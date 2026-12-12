package dev.mokksy.client.genai;

import dev.mokksy.client.MokksyServer;

/** Gemini endpoints at concrete routes, see {@link GenaiStub#vertexPath}; obtain with {@link MokksyServer#genai()}. */
public final class Genai {
  private final MokksyServer server;

  public Genai(MokksyServer server) {
    this.server = server;
  }

  /** {@code generateContent} stub at the given route. */
  public GenaiStub generate(String path) { return new GenaiStub(server, path); }

  /** {@code streamGenerateContent} stub (SSE) at the given route. */
  public GenaiStub stream(String path) { return new GenaiStub(server, path); }
}
