package dev.mokksy.client;

import static org.assertj.core.api.Assertions.assertThat;

import com.google.gson.JsonParser;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.UnaryOperator;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/** The stub payloads must equal the minimal ones of {@code rust/crates/mokksy-client/fixtures}. */
class FixtureTest {
  private static final Path FIXTURES = Path.of("../../rust/crates/mokksy-client/fixtures");

  private static void assertSends(String fixture, Consumer<MokksyServer> call) throws Exception {
    assertPayload(Files.readString(FIXTURES.resolve(fixture + ".json")), call);
  }

  private static void assertPayload(String expectedJson, Consumer<MokksyServer> call) throws Exception {
    var sent = sent(call);
    assertThat(sent).hasSize(1);
    var expected = JsonParser.parseString(expectedJson);
    assertThat(JsonParser.parseString(sent.get(0))).isEqualTo(expected);
  }

  private static List<String> sent(Consumer<MokksyServer> call) throws Exception {
    var sent = new ArrayList<String>();
    var http = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    http.createContext("/", exchange -> {
      var path = exchange.getRequestURI().getPath();
      var request = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
      if (path.equals("/__mokksy/stubs")) sent.add(request);
      var body = (path.equals("/__mokksy/stubs") ? "{\"id\":\"s1\"}" : "ok").getBytes(StandardCharsets.UTF_8);
      exchange.sendResponseHeaders(path.equals("/__mokksy/stubs") ? 201 : 200, body.length);
      exchange.getResponseBody().write(body);
      exchange.close();
    });
    http.start();
    try (var mokksy = MokksyServer.connect("http://127.0.0.1:" + http.getAddress().getPort())) {
      call.accept(mokksy);
    } finally {
      http.stop(0);
    }
    return sent;
  }

  private static <S> void assertReusable(S prefix, UnaryOperator<S> derive, Function<S, RegisteredStub> reply) {
    reply.apply(prefix);
    reply.apply(derive.apply(prefix));
    reply.apply(prefix);
  }

  @Test
  void streamAndModerationDefaults() throws Exception {
    // [CLIENT-66, SRV-144]
    assertPayload("{\"method\":\"POST\",\"path\":\"/s\",\"reply\":{\"kind\":\"stream\",\"steps\":[]}}", m -> m.stream("/s").replyScript(new StreamScript()));
    assertPayload("{\"method\":\"POST\",\"path\":\"/s\",\"reply\":{\"kind\":\"live\"}}", m -> m.stream("/s").replyLive());
    assertPayload("{\"method\":\"POST\",\"path\":\"/s\",\"reply\":{\"kind\":\"live\",\"framing\":\"raw\"}}", m -> m.stream("/s").framing(StreamStub.Framing.RAW).replyLive());
    assertPayload("{\"method\":\"POST\",\"path\":\"/v1/moderations\",\"reply\":{\"kind\":\"openai.moderation\",\"categories\":[]}}", m -> m.openai().moderation().replyFlagged(false));
    assertPayload("{\"method\":\"POST\",\"path\":\"/v1/moderations\",\"reply\":{\"kind\":\"openai.moderation\",\"flagged\":true,\"categories\":[]}}", m -> m.openai().moderation().replyFlagged(true));
  }

  @Test
  void builderMethodsReturnCopies() throws Exception {
    // [CLIENT-93]
    var sent = sent(mokksy -> {
      assertReusable(mokksy.openai().chat().model("m"),
          p -> p.once().header("h", "1").bodyContains("b").userMessageContains("u").toolCall("t").finishReason("length")
              .messageId("id").delay(Duration.ofMillis(1)).delayBetweenChunks(Duration.ofMillis(1)).recordResponse(true),
          p -> p.replyStream(List.of("x")));
      assertReusable(mokksy.openai().responses(),
          p -> p.toolCall("t").delayBetweenChunks(Duration.ofMillis(1)), p -> p.replyStream(List.of("x")));
      assertReusable(mokksy.gemini().model("m").toolCall("a"),
          p -> p.toolCall("b").part("{\"text\":\"p\"}").safetyRating("c", "LOW").usage("{}").finishReason("MAX_TOKENS")
              .modelVersion("v").delayBetweenChunks(Duration.ofMillis(1)),
          p -> p.replyStream(List.of("x")));
      assertReusable(mokksy.openai().moderation().category("a", 1), p -> p.category("b", 1), p -> p.replyFlagged(true));
      assertReusable(mokksy.ollama().chat(), p -> p.toolCall("t").delayBetweenChunks(Duration.ofMillis(1)),
          p -> p.replyStream(List.of("x")));
      assertReusable(mokksy.a2a(),
          p -> p.responseId("1").bareEvents().delayBetweenChunks(Duration.ofMillis(1)), p -> p.replyEvents(List.of()));
      assertReusable(mokksy.stream("/s"), p -> p.framing(StreamStub.Framing.NDJSON), StreamStub::replyLive);
      assertReusable(mokksy.stub(HttpStub.Method.GET, "/h").replyHeader("a", "1"), p -> p.replyHeader("b", "2"),
          p -> p.reply("ok"));
      assertReusable(mokksy.webSocket("/w").replyHeader("a", "1"),
          p -> p.replyHeader("b", "2").onOpen(new StreamScript().chunk("hi")).delayBetweenChunks(Duration.ofMillis(1)),
          WebSocketStub::replyWebSocket);
      assertReusable(mokksy.webSocketMessage("/w"), p -> p.delayBetweenChunks(Duration.ofMillis(1)),
          p -> p.replyMessages(new StreamScript()));
    });
    assertThat(sent).hasSize(30);
    for (int i = 0; i < sent.size(); i += 3) {
      assertThat(sent.get(i + 1)).isNotEqualTo(sent.get(i));
      assertThat(sent.get(i + 2)).isEqualTo(sent.get(i));
    }
  }

  @Test
  void openaiChatText() throws Exception {
    // [CLIENT-66]
    assertSends("openai-chat-text", m -> m.openai().chat().model("gpt-6-luna").replyText("Hello"));
  }

  @Test
  void openaiChatStream() throws Exception {
    // [CLIENT-66]
    assertSends("openai-chat-stream", m -> m.openai().chat().model("gpt-6-luna").replyStream(List.of("Hel", "lo")));
  }

  @Test
  void openaiChatError429() throws Exception {
    // [CLIENT-66]
    assertSends("openai-chat-error-429", m -> m.openai().chat().model("gpt-6-luna")
        .replyError(429, "{\"error\":{\"message\":\"rate limited\"}}", "application/json"));
  }

  @Test
  void anthropicText() throws Exception {
    // [CLIENT-66]
    assertSends("anthropic-text", m -> m.anthropic().messages().model("claude-sonnet-4-5").replyText("Hello"));
  }

  @Test
  void mcpToolText() throws Exception {
    // [CLIENT-66]
    assertSends("mcp-tool-text", m -> m.mcp().method("tools/call").toolName("echo").replyToolText("pong"));
  }

  @Test
  void a2aResult() throws Exception {
    // [CLIENT-66]
    assertSends("a2a-result", m -> m.a2a("/a2a").method("SendMessage")
        .replyResult("{\"message\":{\"role\":\"ROLE_AGENT\",\"parts\":[{\"text\":\"hi\"}]}}"));
  }

  @Test
  void ollamaChatStream() throws Exception {
    // [CLIENT-66]
    assertSends("ollama-chat-stream", m -> m.ollama().chat().model("llama3.2").replyStream(List.of("Hel", "lo")));
  }

  @Test
  void geminiGenerateText() throws Exception {
    // [CLIENT-66]
    assertSends("gemini-generate-text", m -> m.gemini().model("gemini-2.0-flash").replyText("Hello"));
  }

  @Test
  void everyFixtureHasATest() throws Exception {
    // [CLIENT-66]
    var covered = Set.of("openai-chat-text", "openai-chat-stream", "openai-chat-error-429", "anthropic-text",
        "mcp-tool-text", "a2a-result", "ollama-chat-stream", "gemini-generate-text", "http-get-raw");
    // PENDING: the new client API fixtures, skipped until this client is reshaped; then test them and delete this set
    var pendingV2 = Set.of("openai-chat-once-error", "openai-chat-tool-call", "http-post-json",
        "http-body-matchers", "stream-script");
    try (var files = Files.list(FIXTURES)) {
      var names = files.map(f -> f.getFileName().toString().replace(".json", "")).collect(Collectors.toSet());
      assertThat(names).containsExactlyInAnyOrderElementsOf(
          Stream.concat(covered.stream(), pendingV2.stream()).toList());
    }
  }

  @Test
  void scriptPreservesNegativeDelaysForServerValidation() {
    // [CLIENT-66, SRV-144]
    var script = new StreamScript().chunk("a", Duration.ofMillis(-1)).chunk("b");
    assertThat(JsonParser.parseString(script.stepsJson())).isEqualTo(JsonParser.parseString(
        "[{\"action\":\"send\",\"data\":\"a\",\"delayMs\":-1},{\"action\":\"send\",\"data\":\"b\"}]"));
  }

  @Test
  void httpGetRaw() throws Exception {
    // [CLIENT-66]
    assertSends("http-get-raw", m -> m.stub(HttpStub.Method.GET, "/hello").reply("hello"));
  }
}
