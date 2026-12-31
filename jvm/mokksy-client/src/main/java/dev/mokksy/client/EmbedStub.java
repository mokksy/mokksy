package dev.mokksy.client;

import java.util.Arrays;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.stream.Stream;

/**
 * An embeddings endpoint.
 *
 * <pre>{@code
 * mokksy.openai().embeddings().inputContains("cat").replyEmbeddings(new float[] {0.1f, 0.2f});
 * }</pre>
 *
 * @param <S> the builder itself
 * @param <E> the options of {@code replyError}
 */
public abstract class EmbedStub<S extends EmbedStub<S, E>, E extends ReplyFields<E>> extends ModelInputStub<S, E> {
  private final String kind;

  protected EmbedStub(MokksyClient server, String path, String provider, String verb, Supplier<E> errorOptions) {
    super(server, path, provider, errorOptions);
    this.kind = provider + "." + verb;
  }

  /** Replies with one vector per input, in order. */
  public RegisteredStub replyEmbeddings(float[] first, float[]... rest) {
    return replyEmbeddings(Stream.concat(Stream.of(first), Arrays.stream(rest)).toList(), options -> {});
  }

  /** As {@link #replyEmbeddings(float[], float[]...)}, with options. */
  public RegisteredStub replyEmbeddings(List<float[]> vectors, Consumer<? super ReplyOptions> configure) {
    var fields = options(configure);
    fields.add("embeddings", embeddings(vectors));
    return answer(kind, fields, Route.SAME);
  }
}
