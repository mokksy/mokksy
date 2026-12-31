package dev.mokksy.client.ollama;

/**
 * The sampling matchers only Ollama has.
 *
 * @param <S> the builder itself
 */
public sealed interface OllamaSampling<S> permits OllamaChatStub, OllamaGenerateStub {
  S body(String pointer, Object value);

  default S seed(long value) {
    return body("/options/seed", value);
  }

  default S topK(long value) {
    return body("/options/top_k", value);
  }
}
