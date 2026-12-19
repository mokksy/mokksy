package dev.mokksy.client.gemini;

import dev.mokksy.client.MokksyServer;
import dev.mokksy.client.RegisteredStub;
import dev.mokksy.client.Stub;

import java.util.Map;

/**
 * Gemini embeddings: one stub for {@code embedContent}, {@code batchEmbedContents} and Vertex AI {@code predict};
 * obtain with {@link Gemini#embed(String)}.
 *
 * <pre>{@code
 * mokksy.gemini().embed("gemini-embedding-001").taskType("RETRIEVAL_QUERY").replyEmbeddings(new float[] {0.1f, 0.2f});
 * }</pre>
 */
public final class GeminiEmbedStub extends Stub<GeminiEmbedStub> {
  private static final String ROUTES = ":(embedContent|batchEmbedContents|predict)";

  GeminiEmbedStub(MokksyServer server, String path) {
    super(server, path);
    suffixIsRegex(true);
  }

  /** E.g. {@code RETRIEVAL_QUERY}. */
  public GeminiEmbedStub taskType(String v) { return matchEquals("/**/{taskType,task_type}", json(v)); }

  public GeminiEmbedStub outputDimensionality(int v) {
    return matchEquals("/**/outputDimensionality", String.valueOf(v));
  }

  /** Some input contains {@code text}. */
  public GeminiEmbedStub inputContains(String text) { return matchContains("/**/{parts,instances}/*/{text,content}", text); }

  /** One vector per input, in order. */
  public RegisteredStub replyEmbeddings(float[] first, float[]... rest) {
    var all = new float[rest.length + 1][];
    all[0] = first;
    System.arraycopy(rest, 0, all, 1, rest.length);
    return send("gemini.embed", "\"embeddings\":" + json(all), ROUTES, 0);
  }

  /** Priority 1 wins against an equally specific reply. */
  @Override
  public RegisteredStub replyError(int status, String body, String contentType) {
    return send("raw", rawFields(status, body, contentType, Map.of()), ROUTES, 1);
  }
}
