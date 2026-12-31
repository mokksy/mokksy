package dev.mokksy.client.gemini;

import dev.mokksy.client.Match;
import dev.mokksy.client.MokksyClient;
import dev.mokksy.client.RegisteredStub;
import dev.mokksy.client.ReplyOptions;
import java.util.Arrays;
import java.util.List;
import java.util.function.Consumer;
import java.util.stream.Stream;

/**
 * Gemini embeddings: one stub for {@code embedContent}, {@code batchEmbedContents} and Vertex AI {@code predict};
 * obtain with {@link Gemini#embedContent()}.
 *
 * <pre>{@code
 * mokksy.gemini().embedContent().model("gemini-embedding-001").taskType("RETRIEVAL_QUERY")
 *     .replyEmbeddings(new float[] {0.1f, 0.2f});
 * }</pre>
 */
public final class GeminiEmbedStub extends GeminiModelStub<GeminiEmbedStub> {
  GeminiEmbedStub(MokksyClient server, String models) {
    super(server, models, "(embedContent|batchEmbedContents|predict)");
  }

  /** E.g. {@code RETRIEVAL_QUERY}. */
  public GeminiEmbedStub taskType(String value) { return only("/**/{taskType,task_type}", value); }

  public GeminiEmbedStub outputDimensionality(int value) { return only("/**/outputDimensionality", value); }

  /** Some input contains {@code text}. */
  public GeminiEmbedStub inputContains(String text) {
    return body("/**/{parts,instances}/*/{text,content}", Match.contains(text));
  }

  /** Replies with one vector per input, in order. */
  public RegisteredStub replyEmbeddings(float[] first, float[]... rest) {
    return replyEmbeddings(Stream.concat(Stream.of(first), Arrays.stream(rest)).toList(), options -> {});
  }

  /** As {@link #replyEmbeddings(float[], float[]...)}, with options. */
  public RegisteredStub replyEmbeddings(List<float[]> vectors, Consumer<? super ReplyOptions> configure) {
    var fields = options(configure);
    fields.add("embeddings", embeddings(vectors));
    return answer("gemini.embed", fields, modelRoute());
  }
}
