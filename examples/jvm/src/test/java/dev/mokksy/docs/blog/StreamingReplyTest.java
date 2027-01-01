package dev.mokksy.docs.blog;

// [SRV-80, SRV-145]
// snips-start: blog_stream
import com.openai.client.OpenAIClient;
import com.openai.client.okhttp.OpenAIOkHttpClient;
import com.openai.errors.OpenAIException;
import com.openai.errors.RateLimitException;
import com.openai.models.chat.completions.ChatCompletionChunk;
import com.openai.models.chat.completions.ChatCompletionCreateParams;
import dev.mokksy.client.Mokksy;
import dev.mokksy.client.MokksyScope;
import dev.mokksy.client.SseScript;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class StreamingReplyTest {
    final MokksyScope mokksy = Mokksy.shared().scope();
    final OpenAIClient client = OpenAIOkHttpClient.builder()
        .apiKey("test-key").baseUrl(mokksy.baseUrl() + "/v1")
        .maxRetries(0).timeout(Duration.ofSeconds(5))
        .build();

    @AfterEach
    void stop() {
        mokksy.close();
    }

    String renderReply(String model, Consumer<String> render) {
        var params = ChatCompletionCreateParams.builder()
            .model(model)
            .addUserMessage("When does the train leave?")
            .build();
        var text = new StringBuilder();
        var finishReason = new AtomicReference<ChatCompletionChunk.Choice.FinishReason>();
        try (var stream = client.chat().completions().createStreaming(params)) {
            stream.stream().flatMap(chunk -> chunk.choicesOrThrow().stream()).forEach(choice -> {
                choice.deltaOrThrow().content().filter(delta -> !delta.isEmpty()).ifPresent(delta -> {
                    text.append(delta);
                    render.accept(text.toString());
                });
                choice.finishReason().ifPresent(finishReason::set);
            });
        }
        if (!ChatCompletionChunk.Choice.FinishReason.STOP.equals(finishReason.get())) {
            throw new IllegalStateException("Reply did not finish normally");
        }
        return text.toString();
    }
// snips-end: blog_stream

// snips-start: blog_stream_deltas
    @Test
    void rendersPartialText() {
        var model = "train-stream";
        mokksy.openai().chat().model(model).replyStream(List.of("The train leaves", " at 18:10."));
        var updates = new ArrayList<String>();

        var completed = renderReply(model, updates::add);

        assertThat(updates).containsExactly("The train leaves", "The train leaves at 18:10.");
        assertThat(completed).isEqualTo("The train leaves at 18:10.");
    }
// snips-end: blog_stream_deltas

// snips-start: blog_stream_rate_limit
    @Test
    void rendersNothingWhenTheRequestIsRejected() {
        var model = "train-rate-limit";
        mokksy.openai().chat().model(model)
            .replyError(429, "Too many requests", e -> e.type("rate_limit_error"));
        var updates = new ArrayList<String>();

        assertThatThrownBy(() -> renderReply(model, updates::add)).isInstanceOf(RateLimitException.class);
        assertThat(updates).isEmpty();
    }
// snips-end: blog_stream_rate_limit

// snips-start: blog_stream_dropped
    @Test
    void keepsThePartialTextWhenTheConnectionDrops() {
        var model = "train-dropped";
        var chunk = Map.of(
            "id", "chunk-1", "object", "chat.completion.chunk", "created", 0, "model", model,
            "choices", List.of(Map.of("index", 0, "delta", Map.of("content", "The train leaves"))));
        mokksy.sse("/v1/chat/completions").body("/model", model)
            .replyScript(new SseScript().send(chunk).abort(Duration.ofMillis(50)));
        var updates = new ArrayList<String>();

        assertThatThrownBy(() -> renderReply(model, updates::add)).isInstanceOf(OpenAIException.class);
        assertThat(updates).containsExactly("The train leaves");
    }
}
// snips-end: blog_stream_dropped
