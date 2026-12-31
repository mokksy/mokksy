package dev.mokksy.client;

import java.util.function.Supplier;

/**
 * An endpoint whose request names a {@code model} and has an {@code input}.
 *
 * @param <S> the builder itself
 * @param <E> the options of {@code replyError}
 */
public abstract class ModelInputStub<S extends ModelInputStub<S, E>, E extends ReplyFields<E>> extends ProviderStub<S, E> {
  protected ModelInputStub(MokksyClient server, String path, String provider, Supplier<E> errorOptions) {
    super(server, path, provider, errorOptions);
  }

  /** Matches the requested model. */
  public S model(String value) {
    return body("/model", value);
  }

  /** Matches text contained in the input. */
  public S inputContains(String text) {
    return body("/input", Match.contains(text));
  }
}
