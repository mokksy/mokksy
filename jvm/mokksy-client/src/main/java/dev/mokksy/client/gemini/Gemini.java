package dev.mokksy.client.gemini;

import dev.mokksy.client.MokksyServer;

/**
 * Gemini endpoints; obtain with {@link MokksyServer#gemini()}. {@link #model(String)} targets the official Developer API
 * routes by model, {@link #generate(String)} and {@link #stream(String)} take a concrete route such as
 * {@link GeminiStub#vertexPath}.
 */
public final class Gemini {
  private final MokksyServer server;

  public Gemini(MokksyServer server) {
    this.server = server;
  }

  /**
   * Stubs for {@code model} at {@code /v1beta/models/{model}:generateContent} and {@code :streamGenerateContent};
   * {@code replyText} and {@code replyError} answer the first, {@code replyStream} the second.
   */
  public GeminiStub model(String model) { return model(model, "v1beta"); }

  /** As {@link #model(String)} for the SDK's {@code apiVersion}, e.g. {@code v1}. */
  public GeminiStub model(String model, String apiVersion) {
    return new GeminiStub(server, "/" + apiVersion + "/models/" + model, model);
  }

  /** {@code generateContent} stub at the given route. */
  public GeminiStub generate(String path) { return new GeminiStub(server, path); }

  /** {@code streamGenerateContent} stub (SSE) at the given route. */
  public GeminiStub stream(String path) { return new GeminiStub(server, path); }
}
