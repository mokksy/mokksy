package dev.mokksy.client;

import java.util.List;
import java.util.function.Consumer;

/**
 * What the chat builders of every provider offer, under the same names. Use it for provider-neutral test helpers:
 *
 * <pre>{@code
 * static <S extends ChatApi<S, R, ?, ?>, R extends ToolCallReply<R>> RegisteredStub askForWeather(S chat) {
 *   return chat.reply(r -> r.toolCall("get_weather", Map.of("city", "Tallinn")));
 * }
 *
 * askForWeather(mokksy.openai().chat().model("gpt-6-luna"));
 * askForWeather(mokksy.gemini().generateContent());
 * }</pre>
 *
 * @param <S> the builder itself
 * @param <R> a whole reply
 * @param <T> the options of a streamed reply
 * @param <E> the options of {@code replyError}
 */
public interface ChatApi<S extends ChatApi<S, R, T, E>, R extends ToolCallReply<R>, T extends ToolCallReply<T>,
    E extends ProviderStub.RetryOptions<E>> {
  /** The output token limit, whatever the provider calls it, e.g. {@code max_completion_tokens} or {@code num_predict}. */
  S maxOutputTokens(long value);

  S userMessageContains(String text);

  S systemMessageContains(String text);

  /** A tool result in the history contains {@code text}. */
  S toolResultContains(String text);

  /** Configures a whole reply: text, tool calls or both. */
  RegisteredStub reply(Consumer<? super R> configure);

  RegisteredStub replyText(String text);

  RegisteredStub replyText(String text, Consumer<? super R> configure);

  RegisteredStub replyStream(List<String> chunks);

  RegisteredStub replyStream(List<String> chunks, Consumer<? super T> configure);

  RegisteredStub replyError(int status, String message);

  /** An error with the options every provider takes, such as {@code retryAfter}. */
  RegisteredStub replyError(int status, String message, Consumer<? super E> configure);
}
