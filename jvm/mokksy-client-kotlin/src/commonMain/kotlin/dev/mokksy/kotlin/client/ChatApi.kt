package dev.mokksy.kotlin.client

import kotlin.time.Duration

/**
 * What the chat builders of every provider offer, under the same names. Use it for provider-neutral test helpers:
 *
 * ```kotlin
 * suspend fun <S : ChatApi<S>> S.askForWeather() =
 *     toolCall("get_weather", """{"city":"Tallinn"}""").replyToolCalls()
 *
 * mokksy.openai().chat().model("gpt-6-luna").askForWeather()
 * mokksy.gemini().model("gemini-2.0-flash").askForWeather()
 * ```
 */
@Suppress("TooManyFunctions")
public interface ChatApi<S : ChatApi<S>> {
    /** The output token limit, whatever the provider calls it, e.g. `max_completion_tokens` or `num_predict`. */
    public fun maxOutputTokens(value: Long): S

    public fun userMessageContains(text: String): S

    public fun systemMessageContains(text: String): S

    /** A tool result in the history contains [text]. */
    public fun toolResultContains(text: String): S

    /** Adds a tool call to the reply; [arguments] is a JSON object, and a null [id] leaves the id to the server. */
    public fun toolCall(
        name: String,
        arguments: String = "{}",
        id: String? = null,
    ): S

    public fun delayBetweenChunks(value: Duration): S

    public suspend fun replyText(text: String): RegisteredStub

    public suspend fun replyStream(chunks: List<String>): RegisteredStub

    /**
     * Replies with the tool calls and no text. For a stream, use `replyStream(emptyList())`.
     *
     * @throws IllegalStateException if no [toolCall] was added
     */
    public suspend fun replyToolCalls(): RegisteredStub
}
