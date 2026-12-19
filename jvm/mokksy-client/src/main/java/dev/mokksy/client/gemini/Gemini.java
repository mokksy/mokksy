package dev.mokksy.client.gemini;

import dev.mokksy.client.MokksyServer;

/**
 * Gemini endpoints; obtain with {@link MokksyServer#gemini()}. {@link #model(String)} targets the official Developer API
 * routes by model, {@link #generate(String)} and {@link #stream(String)} take a concrete route such as
 * {@link GeminiStub#vertexPath}. {@link #vertex} returns the same group for Vertex AI.
 */
public final class Gemini {
  private final MokksyServer server;
  private final String resource;
  private final String apiVersion;

  public Gemini(MokksyServer server) {
    this(server, "", "v1");
  }

  private Gemini(MokksyServer server, String resource, String apiVersion) {
    this.server = server;
    this.resource = resource;
    this.apiVersion = apiVersion;
  }

  /**
   * Vertex AI routes of {@code project} in {@code location}; their {@code apiVersion} is {@code v1beta1} by default,
   * like the SDK's.
   *
   * <pre>{@code
   * mokksy.gemini().vertex("p", "us-central1").model("gemini-2.0-flash").replyText("Hi");
   * }</pre>
   */
  public Gemini vertex(String project, String location) {
    return new Gemini(server, "/projects/" + project + "/locations/" + location + "/publishers/google", "v1beta1");
  }

  /**
   * Stubs for {@code model} at {@code /v1/models/{model}:generateContent} and {@code :streamGenerateContent};
   * {@code replyText} answers the first, {@code replyStream} the second, {@code replyError} both.
   */
  public GeminiStub model(String model) { return model(model, apiVersion); }

  /** As {@link #model(String)} for the SDK's {@code apiVersion}, e.g. {@code v1beta}. */
  public GeminiStub model(String model, String apiVersion) {
    return new GeminiStub(server, path(model, apiVersion), model);
  }

  /** Embedding stubs for {@code model}. */
  public GeminiEmbedStub embed(String model) { return embed(model, apiVersion); }

  /** As {@link #embed(String)} for the SDK's {@code apiVersion}. */
  public GeminiEmbedStub embed(String model, String apiVersion) {
    return new GeminiEmbedStub(server, path(model, apiVersion));
  }

  private String path(String model, String apiVersion) {
    return "/" + apiVersion + resource + "/models/" + model;
  }

  /** {@code generateContent} stub at the given route. */
  public GeminiStub generate(String path) { return new GeminiStub(server, path); }

  /** {@code streamGenerateContent} stub (SSE) at the given route. */
  public GeminiStub stream(String path) { return new GeminiStub(server, path); }
}
