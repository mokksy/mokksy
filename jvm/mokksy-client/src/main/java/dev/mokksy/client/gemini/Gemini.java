package dev.mokksy.client.gemini;

import dev.mokksy.client.MokksyClient;
import java.util.Objects;

/**
 * Gemini endpoints; obtain with {@link MokksyClient#gemini()}: the Developer API, or Vertex AI after {@link #vertex}.
 * The model is part of the route; without {@code model(..)} a stub answers every model. {@code apiVersion} is the
 * SDK's, {@code v1} by default, or {@code v1beta1} on Vertex AI.
 *
 * <pre>{@code
 * mokksy.gemini().generateContent().model("gemini-2.0-flash").replyText("Hi");
 * mokksy.gemini().vertex("p", "us-central1").generateContent().replyText("Hi");
 * }</pre>
 */
public final class Gemini {
  private final MokksyClient server;
  private final String resource;
  private final String defaultVersion;

  /** Use {@link MokksyClient#gemini()}. */
  public Gemini(MokksyClient server) {
    this(server, "", "v1");
  }

  private Gemini(MokksyClient server, String resource, String defaultVersion) {
    this.server = server;
    this.resource = resource;
    this.defaultVersion = defaultVersion;
  }

  /** The Vertex AI routes of {@code project} in {@code location}. */
  public Gemini vertex(String project, String location) {
    return new Gemini(server, "/projects/" + Objects.requireNonNull(project) + "/locations/"
        + Objects.requireNonNull(location) + "/publishers/google", "v1beta1");
  }

  /** {@code generateContent} and {@code streamGenerateContent}. */
  public GeminiStub generateContent() { return generateContent(defaultVersion); }

  public GeminiStub generateContent(String apiVersion) { return new GeminiStub(server, models(apiVersion)); }

  /** {@code embedContent}, {@code batchEmbedContents} and Vertex AI {@code predict}. */
  public GeminiEmbedStub embedContent() { return embedContent(defaultVersion); }

  public GeminiEmbedStub embedContent(String apiVersion) { return new GeminiEmbedStub(server, models(apiVersion)); }

  /** {@code countTokens}. */
  public GeminiCountTokensStub countTokens() { return countTokens(defaultVersion); }

  public GeminiCountTokensStub countTokens(String apiVersion) {
    return new GeminiCountTokensStub(server, models(apiVersion));
  }

  /** The route up to the model name. */
  private String models(String apiVersion) {
    return "/" + Objects.requireNonNull(apiVersion) + resource + "/models/";
  }
}
