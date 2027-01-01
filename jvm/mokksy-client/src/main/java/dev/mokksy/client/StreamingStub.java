package dev.mokksy.client;

import com.google.gson.JsonObject;
import java.util.function.Consumer;

/**
 * A stub that answers with a stream: a script, or a connection the test drives.
 *
 * @param <S> the builder itself
 * @param <T> the script it replies with
 * @param <C> the handle of a live connection
 */
public abstract sealed class StreamingStub<S extends StreamingStub<S, T, C>, T, C> extends PlainStub<S>
    permits StreamStub, SseStub {
  StreamingStub(MokksyClient server, String method, String path) {
    super(server, method, path);
  }

  /** Replies with the steps of the script. */
  public RegisteredStub replyScript(T script) {
    return replyScript(script, options -> {});
  }

  /** As {@link #replyScript(Object)}, with options. */
  public RegisteredStub replyScript(T script, Consumer<? super ReplyOptions> configure) {
    var fields = options(configure);
    steps(script).addTo(fields, "steps");
    return answer(scriptKind(), framed(fields), Route.SAME);
  }

  /** Holds the connection open; {@link LiveStub#awaitConnection} returns it once the client has connected. */
  public LiveStub<C> replyLive() {
    return replyLive(options -> {});
  }

  /** As {@link #replyLive()}, with options. */
  public LiveStub<C> replyLive(Consumer<? super ReplyOptions> configure) {
    var server = server();
    return answerLive(liveKind(), framed(options(configure)), id -> connection(server, id));
  }

  abstract String scriptKind();

  abstract String liveKind();

  abstract Steps steps(T script);

  abstract C connection(MokksyClient server, String id);

  JsonObject framed(JsonObject fields) {
    return fields;
  }
}
