package dev.mokksy.client;

import java.time.Duration;
import java.util.List;

/**
 * What the chat builders of every provider offer, under the same names. Use it for provider-neutral test helpers:
 *
 * <pre>{@code
 * static <S extends ChatApi<S>> RegisteredStub askForWeather(S chat) {
 *   return chat.toolCall("get_weather", "{\"city\":\"Tallinn\"}").replyToolCalls();
 * }
 *
 * askForWeather(mokksy.openai().chat().model("gpt-6-luna"));
 * askForWeather(mokksy.gemini().model("gemini-2.0-flash"));
 * }</pre>
 *
 * @param <S> the builder itself
 */
public interface ChatApi<S extends ChatApi<S>> {
  /** The output token limit, whatever the provider calls it, e.g. {@code max_completion_tokens} or {@code num_predict}. */
  S maxOutputTokens(long v);

  S userMessageContains(String text);

  S systemMessageContains(String text);

  /** A tool result in the history contains {@code text}. */
  S toolResultContains(String text);

  /** Adds a tool call without arguments to the reply. */
  default S toolCall(String name) { return toolCall(name, "{}"); }

  /** Adds a tool call to the reply; {@code argumentsJson} is a JSON object. */
  default S toolCall(String name, String argumentsJson) { return toolCall(name, argumentsJson, null); }

  /** As {@link #toolCall(String, String)}, with the call {@code id}; {@code null} leaves it to the server. */
  S toolCall(String name, String argumentsJson, String id);

  S delayBetweenChunks(Duration v);

  RegisteredStub replyText(String text);

  RegisteredStub replyStream(List<String> chunks);

  /**
   * Replies with the tool calls and no text. For a stream, use {@code replyStream(List.of())}.
   *
   * @throws IllegalStateException if no {@link #toolCall} was added
   */
  RegisteredStub replyToolCalls();
}
