package dev.mokksy.client;

import dev.langchain4j.exception.HttpException;
import dev.langchain4j.exception.LangChain4jException;
import dev.langchain4j.model.anthropic.AnthropicChatModel;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.time.Duration;

import static dev.langchain4j.data.message.SystemMessage.systemMessage;
import static dev.langchain4j.data.message.UserMessage.userMessage;
import static dev.langchain4j.model.anthropic.AnthropicChatModelName.CLAUDE_HAIKU_4_5_20251001;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

class AnthropicErrorsTest {

    public static final Duration TIMEOUT = Duration.ofSeconds(3);

    private MokksyServer MOCK;
    private ChatModel model;

    @BeforeEach
    void start() {
        MOCK = MokksyServer.shared().scope();
        model = AnthropicChatModel.builder()
            .apiKey("dummy-key")
            .baseUrl(MOCK.baseUrl() + "/v1")
            .modelName(CLAUDE_HAIKU_4_5_20251001)
            .maxTokens(20)
            .timeout(TIMEOUT)
            .logRequests(true)
            .logResponses(true)
            .build();
    }

    @AfterEach
    void stop() {
        try {
            MOCK.verifyNoUnexpectedRequests();
        } finally {
            MOCK.close();
        }
    }

    /**
     * See <a href="https://docs.anthropic.com/en/api/errors#http-errors">Anthropic HTTP errors</a>
     */
    @ParameterizedTest
    @CsvSource({
        "400, invalid_request_error, dev.langchain4j.exception.InvalidRequestException",
        "401, authentication_error, dev.langchain4j.exception.AuthenticationException",
        "403, permission_error, dev.langchain4j.exception.AuthenticationException",
        "404, not_found_error, dev.langchain4j.exception.ModelNotFoundException",
        "413, request_too_large, dev.langchain4j.exception.InvalidRequestException",
        "429, rate_limit_error, dev.langchain4j.exception.RateLimitException",
        "500, api_error, dev.langchain4j.exception.InternalServerException",
        "529, overloaded_error, dev.langchain4j.exception.InternalServerException",
    })
    void shouldHandleErrorResponse(int httpStatusCode, String type, Class<LangChain4jException> exceptionType) {
        // [CLIENT-23]
        final var question = "Respond with error " + httpStatusCode + ": " + type;
        final var errorMessage = "Error: " + type;

        // language=json
        final var responseBody =
            """
                {
                  "type": "error",
                  "error": {
                    "type": "%s",
                    "message": "%s"
                  }
                }
                """
                .formatted(type, errorMessage);

        MOCK.anthropic().messages()
            .systemMessageContains(type)
            .userMessageContains(question)
            .replyError(httpStatusCode, responseBody, "application/json");

        // when-then
        final var chatRequest = ChatRequest.builder().messages(
            systemMessage("Let's test " + type),
            userMessage(question)
        ).build();

        assertThatExceptionOfType(exceptionType)
            .as("Handle Http status code: %s", httpStatusCode)
            // when
            .isThrownBy(() -> model.chat(chatRequest))
            .satisfies(ex -> {
                assertThat(ex.getMessage())
                    .as("message")
                    .isEqualTo(responseBody);
                assertThat(ex.getCause())
                    .isInstanceOf(HttpException.class)
                    .satisfies(cause ->
                        assertThat(((HttpException) cause).statusCode())
                            .as("statusCode")
                            .isEqualTo(httpStatusCode)
                    );
            });
    }

    @Test
    void shouldHandleTimeout() {
        // [CLIENT-21]
        // given
        final var question = "Simulate timeout " + System.currentTimeMillis();
        MOCK.anthropic().messages()
            .userMessageContains(question)
            .delay(TIMEOUT.plusMillis(200))
            .replyText("You should never see this");

        // when-then
        final var chatRequest = ChatRequest.builder()
            .messages(userMessage(question))
            .build();

        assertThatExceptionOfType(RuntimeException.class)
            // when
            .isThrownBy(() -> model.chat(chatRequest))
            .withMessageContaining("time");
    }
}
