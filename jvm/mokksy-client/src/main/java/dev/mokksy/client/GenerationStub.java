package dev.mokksy.client;

import com.google.gson.JsonObject;
import java.util.List;
import java.util.Objects;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * A text generation endpoint. {@code replyText} and {@code reply} answer a request that asks for no stream,
 * {@code replyStream} one that does, {@code replyError} both.
 *
 * @param <S> the builder itself
 * @param <R> a whole reply
 * @param <T> the options of a streamed reply
 * @param <E> the options of {@code replyError}
 */
public abstract class GenerationStub<S extends GenerationStub<S, R, T, E>, R extends ReplyFields<R>,
    T extends ReplyFields<T>, E extends ReplyFields<E>> extends ProviderStub<S, E> {
  /** The request fields of the sampling matchers. */
  protected record SamplingPaths(String temperature, String topP, String maxOutputTokens) {
    public SamplingPaths {}
  }

  private final String kind;
  private final SamplingPaths paths;
  private final Supplier<R> replyType;
  private final Supplier<T> streamType;

  protected GenerationStub(MokksyClient server, String path, String kind, SamplingPaths paths,
      Supplier<R> replyType, Supplier<T> streamType, Supplier<E> errorOptions) {
    super(server, path, kind.substring(0, kind.indexOf('.')), errorOptions);
    this.kind = kind;
    this.paths = paths;
    this.replyType = replyType;
    this.streamType = streamType;
  }

  /** Matches the requested model. */
  public S model(String value) {
    return only("/model", value);
  }

  public S temperature(double value) {
    return only(paths.temperature(), Match.near(value));
  }

  public S topP(double value) {
    return only(paths.topP(), Match.near(value));
  }

  /** The output token limit, whatever the provider calls it, e.g. {@code max_completion_tokens} or {@code num_predict}. */
  public S maxOutputTokens(long value) {
    return only(paths.maxOutputTokens(), value);
  }

  /** Configures a whole reply, for example {@code reply(r -> r.toolCall("get_weather"))}. */
  public RegisteredStub reply(Consumer<? super R> configure) {
    return generate(false, configured(replyType.get(), configure));
  }

  /** Replies with text. */
  public RegisteredStub replyText(String text) {
    return replyText(text, options -> {});
  }

  /** Replies with text and other reply fields; the text cannot be set a second time. */
  public RegisteredStub replyText(String text, Consumer<? super R> configure) {
    var options = replyType.get();
    options.set("text", Objects.requireNonNull(text));
    return generate(false, configured(options, configure));
  }

  /** Replies with a stream, one event per chunk. */
  public RegisteredStub replyStream(List<String> chunks) {
    return replyStream(chunks, options -> {});
  }

  /** As {@link #replyStream(List)}, with options. */
  public RegisteredStub replyStream(List<String> chunks, Consumer<? super T> configure) {
    var fields = new JsonObject();
    fields.add("chunks", tree(List.copyOf(chunks)));
    configured(streamType.get(), configure).entrySet().forEach(e -> fields.add(e.getKey(), e.getValue()));
    return generate(true, fields);
  }

  private RegisteredStub generate(boolean stream, JsonObject fields) {
    validate(stream, fields);
    var route = route(stream);
    return answer(stream ? kind + ".stream" : kind, fields, route);
  }

  /** Rejects a reply the provider cannot send. */
  protected void validate(boolean stream, JsonObject fields) {
    if (!stream && !fields.has("text") && !fields.has("toolCalls")) {
      throw new IllegalArgumentException("Reply needs text or a tool call");
    }
  }

  /** What the API does when the request has no {@code stream} flag. */
  protected boolean streamsByDefault() {
    return false;
  }

  /** The route a whole or streamed reply answers. */
  protected Route route(boolean stream) {
    return Route.matching(streamIs(stream, streamsByDefault()));
  }

  @Override
  protected boolean errorOffset() {
    return true;
  }
}
