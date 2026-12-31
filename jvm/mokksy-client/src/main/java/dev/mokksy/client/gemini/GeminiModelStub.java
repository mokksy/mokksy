package dev.mokksy.client.gemini;

import dev.mokksy.client.MokksyClient;
import dev.mokksy.client.ProviderStub;
import dev.mokksy.client.ProviderStub.ErrorOptions;
import java.util.List;
import java.util.Objects;

/**
 * A Gemini endpoint other than generation, on the model in its path.
 *
 * @param <S> the builder itself
 */
public abstract class GeminiModelStub<S extends GeminiModelStub<S>> extends ProviderStub<S, ErrorOptions> {
  private final String verbs;
  private String model;

  GeminiModelStub(MokksyClient server, String models, String verbs) {
    super(server, models, "gemini", TYPED);
    this.verbs = verbs;
  }

  /** The model of the route; any model unless set. */
  public S model(String name) {
    S next = copy();
    ((GeminiModelStub<S>) next).model = Objects.requireNonNull(name);
    return next;
  }

  final Route modelRoute() {
    return new Route(GeminiRoutes.path(path(), model, verbs), GeminiRoutes.isRegex(model, verbs), List.of());
  }

  @Override
  protected Route errorRoute() {
    return modelRoute();
  }
}
