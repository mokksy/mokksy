package dev.mokksy.client.ollama;

/**
 * The sampling matchers only Ollama has.
 *
 * @param <S> the builder itself
 */
public sealed interface OllamaSampling<S> permits OllamaChatStub, OllamaGenerateStub {
  S seed(long value);

  S topK(long value);
}
