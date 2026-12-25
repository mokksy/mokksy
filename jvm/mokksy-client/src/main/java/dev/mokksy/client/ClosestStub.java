package dev.mokksy.client;

import java.util.List;

/**
 * For an unmatched {@link RecordedRequest}, the stub that met the most conditions without matching, and the
 * conditions it failed.
 *
 * <pre>{@code
 * for (var miss : mokksy.unmatchedRequests()) {
 *     var closest = miss.closestStub();
 *     if (closest != null) System.out.println(closest.id() + " failed " + closest.failed());
 * }
 * }</pre>
 */
public final class ClosestStub {
  private final String id;
  private final String name;
  private final List<String> failed;

  ClosestStub(String id, String name, List<String> failed) {
    this.id = id;
    this.name = name;
    this.failed = List.copyOf(failed);
  }

  public String id() {
    return id;
  }

  /** The stub's name; {@code null} if it has none. */
  public String name() {
    return name;
  }

  /** The conditions the stub did not meet. */
  public List<String> failed() {
    return failed;
  }

  @Override
  public String toString() {
    return "ClosestStub{id=" + id + ", name=" + name + ", failed=" + failed + "}";
  }
}
