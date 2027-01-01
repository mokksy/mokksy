package dev.mokksy.client;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.UnaryOperator;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

/** The stub payloads must equal the minimal ones of {@code rust/crates/mokksy-client/fixtures}. */
class FixtureTest {
  @Test
  void configuredHttpReplyIsValidatedAndSerialized() throws Exception {
    // [CLIENT-100]
    assertPayload("{\"method\":\"POST\",\"path\":\"/items\",\"reply\":{\"kind\":\"raw\",\"status\":201,\"body\":\"created\",\"headers\":{\"location\":\"/items/42\"}}}",
        m -> m.post("/items").reply(r -> r.status(201).body("created").header("location", "/items/42")));
    assertThatThrownBy(() -> sent(m -> m.post("/items").reply(r -> r.status(204).body("invalid"))))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> sent(m -> m.post("/items").reply(r -> {})))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void policyAndQueryAreCopiedAndSerialized() throws Exception {
    // [CLIENT-93, CLIENT-99]
    assertPayload("{\"method\":\"POST\",\"path\":\"/orders\",\"name\":\"urgent order\",\"priority\":2,\"query\":{\"dryRun\":\"true\"},\"reply\":{\"kind\":\"raw\",\"body\":\"ok\",\"contentType\":\"text/plain\"}}",
        m -> {
          var base = m.post("/orders");
          var configured = base.named("urgent order").priority(2).query("dryRun", "true");
          configured.replyText("ok");
        });
  }

  @Test
  void derivedHeadersAndQueriesLeaveBaseUnchanged() throws Exception {
    // [CLIENT-93, CLIENT-99]
    var requests = sent(m -> {
      var base = m.post("/orders").header("x-tenant", "first").query("dryRun", "false");
      base.header("x-tenant", "second").query("dryRun", "true").priority(2).named("derived").replyText("ok");
      base.replyText("ok");
    });
    assertThat(requests).hasSize(2);
    assertThat(JsonParser.parseString(requests.get(0))).isEqualTo(JsonParser.parseString(
        "{\"method\":\"POST\",\"path\":\"/orders\",\"name\":\"derived\",\"headers\":{\"x-tenant\":\"second\"},\"query\":{\"dryRun\":\"true\"},\"priority\":2,\"reply\":{\"kind\":\"raw\",\"body\":\"ok\",\"contentType\":\"text/plain\"}}"));
    assertThat(JsonParser.parseString(requests.get(1))).isEqualTo(JsonParser.parseString(
        "{\"method\":\"POST\",\"path\":\"/orders\",\"headers\":{\"x-tenant\":\"first\"},\"query\":{\"dryRun\":\"false\"},\"reply\":{\"kind\":\"raw\",\"body\":\"ok\",\"contentType\":\"text/plain\"}}"));
  }

  @Test
  void nativeBodyMatchersProduceWireConditions() throws Exception {
    // [CLIENT-97]
    assertPayload("{\"method\":\"POST\",\"path\":\"/orders\",\"match\":[{\"path\":\"/id\",\"equals\":\"123\"},{\"path\":\"/note\",\"contains\":\"urgent\"},{\"path\":\"/reference\",\"matches\":\"ord-[0-9]+\"},{\"path\":\"/total\",\"near\":9.99},{\"path\":\"/rate\",\"near\":0.5,\"epsilon\":0.01}],\"reply\":{\"kind\":\"raw\",\"body\":\"ok\",\"contentType\":\"text/plain\"}}",
        m -> m.post("/orders").body("/id", "123")
            .body("/note", Match.contains("urgent")).body("/reference", Match.matches("ord-[0-9]+"))
            .body("/total", Match.near(9.99)).body("/rate", Match.near(0.5, 0.01)).replyText("ok"));
    assertThatThrownBy(() -> Match.near(Double.NaN)).isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> Match.near(1, -1)).isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> Match.matcher("/value", Map.of("number", Double.NaN)))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> Match.matcher("/value", new JsonPrimitive(Double.NaN)))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> Match.matcher("/value", null)).isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void nativeJsonRetainsNullMembers() throws Exception {
    // [CLIENT-97, CLIENT-100]
    var value = new HashMap<String, Object>();
    value.put("present", null);
    assertPayload("{\"method\":\"POST\",\"path\":\"/x\",\"match\":[{\"path\":\"/value\",\"equals\":{\"present\":null}}],\"reply\":{\"kind\":\"raw\",\"body\":{\"present\":null}}}",
        m -> m.post("/x").body("/value", value).replyJson(value));
  }

  @Test
  void websocketScriptRetainsChunkDelay() throws Exception {
    // [CLIENT-60, CLIENT-102]
    var script = new StreamScript(Duration.ofMillis(25)).send("a");
    assertPayload("{\"method\":\"GET\",\"path\":\"/ws\",\"reply\":{\"kind\":\"websocket\",\"open\":[{\"action\":\"send\",\"data\":\"a\"}],\"chunkDelayMs\":25}}",
        m -> m.webSocket("/ws").onOpen().reply(script));
    assertPayload("{\"method\":\"GET\",\"path\":\"/ws\",\"reply\":{\"kind\":\"websocketMessage\",\"steps\":[{\"action\":\"send\",\"data\":\"a\"}],\"chunkDelayMs\":25}}",
        m -> m.webSocket("/ws").onMessage().reply(script));
  }

  @Test
  void websocketMessageKeepsHandshakeConditions() throws Exception {
    // [CLIENT-93, CLIENT-114]
    assertPayload("{\"method\":\"GET\",\"path\":\"/ws\",\"headers\":{\"x-tenant\":\"one\"},\"query\":{\"key\":\"value\"},\"match\":[{\"path\":\"/type\",\"equals\":\"ping\"}],\"priority\":2,\"reply\":{\"kind\":\"websocketMessage\",\"steps\":[{\"action\":\"send\",\"data\":\"pong\"}]}}",
        m -> m.webSocket("/ws").header("x-tenant", "one").query("key", "value").priority(2)
            .onMessage().body("/type", "ping").reply(new StreamScript().send("pong")));
  }

  @Test
  void streamScriptStepsDoNotMutateTheirSource() throws Exception {
    // [CLIENT-93]
    var base = new StreamScript().send("first");
    var extended = base.send("second");
    var prefix = "{\"method\":\"POST\",\"path\":\"/s\",\"reply\":{\"kind\":\"stream\",\"steps\":[{\"action\":\"send\",\"data\":\"first\"}";
    assertPayload(prefix + ",{\"action\":\"send\",\"data\":\"second\"}]}}", m -> m.stream("/s").replyScript(extended));
    assertPayload(prefix + "]}}", m -> m.stream("/s").replyScript(base));
  }

  private static final Path FIXTURES = Path.of("../../rust/crates/mokksy-client/fixtures");

  private static void assertSends(String fixture, Consumer<MokksyClient> call) throws Exception {
    assertPayload(Files.readString(FIXTURES.resolve(fixture + ".json")), call);
  }

  private static void assertPayload(String expectedJson, Consumer<MokksyClient> call) throws Exception {
    var sent = sent(call);
    assertThat(sent).hasSize(1);
    var expected = JsonParser.parseString(expectedJson);
    assertThat(JsonParser.parseString(sent.get(0))).isEqualTo(expected);
  }

  private static List<String> sent(Consumer<MokksyClient> call) throws Exception {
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
    try (var mokksy = Mokksy.connect("http://127.0.0.1:" + http.getAddress().getPort())) {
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
    assertPayload("{\"method\":\"POST\",\"path\":\"/s\",\"reply\":{\"kind\":\"live\",\"framing\":\"ndjson\"}}", m -> m.stream("/s").framing(StreamStub.Framing.NDJSON).replyLive());
    assertPayload("{\"method\":\"POST\",\"path\":\"/s\",\"reply\":{\"kind\":\"live\"}}", m -> m.stream("/s").framing(StreamStub.Framing.RAW).replyLive());
    assertPayload("{\"method\":\"POST\",\"path\":\"/v1/moderations\",\"reply\":{\"kind\":\"openai.moderation\",\"categories\":[]}}", m -> m.openai().moderations().reply(r -> r.flagged(false)));
    assertPayload("{\"method\":\"POST\",\"path\":\"/v1/moderations\",\"reply\":{\"kind\":\"openai.moderation\",\"flagged\":true,\"categories\":[]}}", m -> m.openai().moderations().reply(r -> r.flagged(true)));
  }

  @Test
  void builderMethodsReturnCopies() throws Exception {
    // [CLIENT-93]
    var sent = sent(mokksy -> {
      assertReusable(mokksy.openai().chat().model("m"),
          p -> p.once().header("h", "1").bodyContains("b").userMessageContains("u").recordResponse(true),
          p -> p.replyStream(List.of("x")));
      assertReusable(mokksy.openai().responses(), p -> p.instructionsContains("t"), p -> p.replyStream(List.of("x")));
      assertReusable(mokksy.gemini().generateContent(), p -> p.model("m").seed(1), p -> p.replyStream(List.of("x")));
      assertReusable(mokksy.gemini().embedContent(), p -> p.model("m"), p -> p.replyEmbeddings(new float[] {1}));
      assertReusable(mokksy.openai().moderations().model("a"), p -> p.inputContains("b"), p -> p.reply(r -> r.flagged(true)));
      assertReusable(mokksy.ollama().chat(), p -> p.topK(1), p -> p.replyStream(List.of("x")));
      assertReusable(mokksy.a2a(), p -> p.method("m"), p -> p.replyEvents(List.of()));
      assertReusable(mokksy.stream("/s"), p -> p.framing(StreamStub.Framing.NDJSON), StreamStub::replyLive);
      assertReusable(mokksy.get("/h").header("a", "1"), p -> p.header("b", "2"),
          p -> p.replyText("ok"));
      assertReusable(mokksy.webSocket("/w").replyHeader("a", "1"),
          p -> p.replyHeader("b", "2"),
          p -> p.onOpen().reply(new StreamScript(Duration.ofMillis(1)).send("hi")));
      assertReusable(mokksy.webSocket("/w").onMessage(), p -> p.bodyContains("x"),
          p -> p.reply(new StreamScript(Duration.ofMillis(1))));
    });
    assertThat(sent).hasSize(33);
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
        .replyResult(Map.of("message", Map.of("role", "ROLE_AGENT", "parts", List.of(Map.of("text", "hi"))))));
  }

  @Test
  void ollamaChatStream() throws Exception {
    // [CLIENT-66]
    assertSends("ollama-chat-stream", m -> m.ollama().chat().model("llama3.2").replyStream(List.of("Hel", "lo")));
  }

  @Test
  void geminiGenerateText() throws Exception {
    // [CLIENT-66]
    assertSends("gemini-generate-text", m -> m.gemini().generateContent().model("gemini-2.0-flash").replyText("Hello"));
  }

  @Test
  void everyFixtureHasATest() throws Exception {
    // [CLIENT-66]
    var covered = Set.of("openai-chat-text", "openai-chat-stream", "anthropic-text", "mcp-tool-text", "a2a-result",
        "ollama-chat-stream", "gemini-generate-text", "http-get-raw", "stream-script", "http-post-json",
        "http-body-matchers", "openai-chat-once-error", "openai-chat-tool-call", "gemini-count-tokens",
        "websocket-message", "live-stream", "openai-embeddings", "openai-moderation",
        "sse-script", "sse-live");
    try (var files = Files.list(FIXTURES)) {
      var names = files.map(f -> f.getFileName().toString().replace(".json", "")).collect(Collectors.toSet());
      assertThat(names).containsExactlyInAnyOrderElementsOf(covered);
    }
  }

  @Test
  void streamScriptFixture() throws Exception {
    // [CLIENT-60, CLIENT-66, CLIENT-112]
    var script = new StreamScript(Duration.ofMillis(5))
        .send("Hel")
        .send(Map.of("delta", "lo"), Duration.ofMillis(10))
        .error("upstream failed")
        .abort();
    assertSends("stream-script", m -> m.stream("/events").replyScript(script));
  }

  @Test
  void sseScriptFixture() throws Exception {
    // [CLIENT-66, CLIENT-125]
    var script = new SseScript(Duration.ofMillis(5))
        .comment("keep-alive")
        .send("Hel")
        .send(Map.of("delta", "lo"), Duration.ofMillis(10),
            e -> e.event("delta").id("1").retry(Duration.ofSeconds(3)))
        .sendRaw("data: cut")
        .error("upstream failed")
        .abort();
    assertSends("sse-script", m -> m.sse("/events").replyScript(script));
  }

  @Test
  void sseLiveFixture() throws Exception {
    // [CLIENT-66, CLIENT-125]
    assertSends("sse-live", m -> m.sse("/live").replyLive());
  }

  @Test
  void httpPostJsonFixture() throws Exception {
    // [CLIENT-66, CLIENT-100]
    assertSends("http-post-json", m -> m.post("/payments")
        .replyJson(Map.of("id", "pay_1", "status", "pending"), r -> r.status(201)));
  }

  @Test
  void openaiChatOnceErrorFixture() throws Exception {
    // [CLIENT-66, CLIENT-105]
    assertSends("openai-chat-once-error", m -> m.openai().chat().model("gpt-4o")
        .userMessageContains("Tallinn").once()
        .replyError(429, "Slow down", e -> e.retryAfter(Duration.ofSeconds(1))));
  }

  @Test
  void explicitZeroErrorPriorityKeepsRouteConditions() throws Exception {
    // [CLIENT-105]
    assertPayload("{\"method\":\"POST\",\"path\":\"/v1/chat/completions\",\"match\":[{\"path\":\"/model\",\"equals\":\"gpt-4o\"},{\"path\":\"method\",\"equals\":\"POST\"}],\"reply\":{\"kind\":\"openai.error\",\"status\":429,\"message\":\"Slow down\"}}",
        m -> m.openai().chat().model("gpt-4o").priority(0).replyError(429, "Slow down"));
    // the offset stays and only the number changes, also with once(); whole replies have no chunkDelay (CLIENT-108)
    assertPayload("{\"method\":\"POST\",\"path\":\"/v1/chat/completions\",\"once\":true,\"priority\":5,\"match\":[{\"path\":\"method\",\"equals\":\"POST\"}],\"reply\":{\"kind\":\"openai.error\",\"status\":429,\"message\":\"Slow down\"}}",
        m -> m.openai().chat().once().priority(5).replyError(429, "Slow down"));
    assertThatThrownBy(() -> sent(m -> m.openai().chat().replyError(429, "Slow down",
        e -> e.retryAfter(Duration.ofSeconds(Long.MAX_VALUE, 1_000_000)))))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void responsesErrorKeepsMatchersAndOverridesPriority() throws Exception {
    // [CLIENT-105]
    assertPayload("{\"method\":\"POST\",\"path\":\"/v1/responses\",\"match\":[{\"path\":\"/model\",\"equals\":\"test-model\"},{\"path\":\"method\",\"equals\":\"POST\"}],\"reply\":{\"kind\":\"openai.error\",\"status\":429,\"message\":\"Slow down\"}}",
        m -> m.openai().responses().model("test-model").priority(0).replyError(429, "Slow down"));
    assertPayload("{\"method\":\"POST\",\"path\":\"/v1/responses\",\"priority\":1,\"match\":[{\"path\":\"method\",\"equals\":\"POST\"}],\"reply\":{\"kind\":\"openai.error\",\"status\":429,\"message\":\"Slow down\",\"type\":\"rate_limit_error\",\"headers\":{\"retry-after\":\"2\"}}}",
        m -> m.openai().responses().replyError(429, "Slow down",
            e -> e.type("rate_limit_error").retryAfter(Duration.ofMillis(1001))));
  }

  @Test
  void nonStreamingOpenaiErrorsDoNotAddStreamCondition() throws Exception {
    // [CLIENT-105, CLIENT-106]
    assertPayload("{\"method\":\"POST\",\"path\":\"/v1/embeddings\",\"priority\":1,\"match\":[{\"path\":\"/model\",\"equals\":\"m\"}],\"reply\":{\"kind\":\"openai.error\",\"status\":429,\"message\":\"retry\",\"headers\":{\"retry-after\":\"1\"}}}",
        m -> m.openai().embeddings().model("m").replyError(429, "retry", e -> e.retryAfter(Duration.ofMillis(1))));
    assertPayload("{\"method\":\"POST\",\"path\":\"/v1/moderations\",\"priority\":1,\"reply\":{\"kind\":\"openai.error\",\"status\":400,\"message\":\"bad\"}}",
        m -> m.openai().moderations().replyError(400, "bad"));
  }

  @Test
  void embeddingsRejectMissingAndNonFiniteVectors() {
    // [CLIENT-109]
    assertThatThrownBy(() -> sent(m -> m.openai().embeddings().replyEmbeddings(List.of(), r -> {})))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> sent(m -> m.ollama().embed().replyEmbeddings(new float[] {Float.NaN})))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void ollamaErrorsMatchStreamingAndNonStreamingRoutes() throws Exception {
    // [CLIENT-105, CLIENT-106]
    assertPayload("{\"method\":\"POST\",\"path\":\"/api/chat\",\"priority\":1,\"match\":[{\"path\":\"/model\",\"equals\":\"m\"},{\"path\":\"method\",\"equals\":\"POST\"}],\"reply\":{\"kind\":\"ollama.error\",\"status\":500,\"message\":\"bad\",\"headers\":{\"retry-after\":\"1\"}}}",
        m -> m.ollama().chat().model("m").replyError(500, "bad", e -> e.retryAfter(Duration.ofMillis(1))));
    assertPayload("{\"method\":\"POST\",\"path\":\"/api/embed\",\"priority\":1,\"reply\":{\"kind\":\"ollama.error\",\"status\":400,\"message\":\"bad\"}}",
        m -> m.ollama().embed().replyError(400, "bad"));
  }

  @Test
  void openaiChatToolCallFixture() throws Exception {
    // [CLIENT-66, CLIENT-100, CLIENT-101]
    assertSends("openai-chat-tool-call", m -> m.openai().chat().model("gpt-4o")
        .userMessageContains("weather").reply(r -> r.toolCall("get_weather", Map.of("city", "Tallinn"))));
  }

  @Test
  void chatReplyOptionsAreSerialized() throws Exception {
    // [CLIENT-101, CLIENT-102, CLIENT-109]
    assertPayload("{\"method\":\"POST\",\"path\":\"/v1/chat/completions\",\"match\":[{\"path\":\"/stream\",\"equalsOrMissing\":false}],\"reply\":{\"kind\":\"openai.chat\",\"text\":\"hello\",\"messageId\":\"msg-1\",\"finishReason\":\"length\",\"delayMs\":5,\"toolCalls\":[{\"name\":\"lookup\",\"arguments\":{},\"id\":\"call-1\"}]}}",
        m -> m.openai().chat().reply(r -> r.text("hello").messageId("msg-1").finishReason("length")
            .delay(Duration.ofMillis(5)).toolCall("lookup", Map.of(), "call-1")));
    assertThatThrownBy(() -> sent(m -> m.openai().chat().reply(r -> r.text("x").delay(Duration.ofNanos(1)))))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void chatTextReplyAcceptsTrailingOptions() throws Exception {
    // [CLIENT-100, CLIENT-102]
    assertPayload("{\"method\":\"POST\",\"path\":\"/v1/chat/completions\",\"match\":[{\"path\":\"/stream\",\"equalsOrMissing\":false}],\"reply\":{\"kind\":\"openai.chat\",\"text\":\"hello\",\"messageId\":\"msg-1\"}}",
        m -> m.openai().chat().replyText("hello", r -> r.messageId("msg-1")));
    assertThatThrownBy(() -> sent(m -> m.openai().chat().replyText("a", r -> r.text("b"))))
        .isInstanceOf(IllegalStateException.class);
  }

  @Test
  void chatStreamReplyAcceptsTrailingOptions() throws Exception {
    // [CLIENT-101, CLIENT-102, CLIENT-109]
    assertPayload("{\"method\":\"POST\",\"path\":\"/v1/chat/completions\",\"match\":[{\"path\":\"/stream\",\"equals\":true}],\"reply\":{\"kind\":\"openai.chat.stream\",\"chunks\":[\"a\",\"b\"],\"messageId\":\"msg-1\",\"finishReason\":\"length\",\"delayMs\":5,\"chunkDelayMs\":10,\"toolCalls\":[{\"name\":\"lookup\",\"arguments\":{},\"id\":\"call-1\"}]}}",
        m -> m.openai().chat().replyStream(List.of("a", "b"), r -> r.messageId("msg-1")
            .finishReason("length").delay(Duration.ofMillis(5)).chunkDelay(Duration.ofMillis(10))
            .toolCall("lookup", Map.of(), "call-1")));
    assertThatThrownBy(() -> sent(m -> m.openai().chat().replyStream(List.of("x"), r -> r.chunkDelay(Duration.ofNanos(1)))))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void jsonStringIsAStringAndReplyHeadersAreKept() throws Exception {
    // [CLIENT-100]
    assertPayload("{\"method\":\"POST\",\"path\":\"/value\",\"reply\":{\"kind\":\"raw\",\"body\":\"\\\"hello\\\"\",\"headers\":{\"x-result\":\"ok\"}}}",
        m -> m.post("/value").replyJson("hello", r -> r.header("x-result", "ok")));
  }

  @Test
  void httpBodyMatchersFixture() throws Exception {
    // [CLIENT-66, CLIENT-97, CLIENT-99]
    assertSends("http-body-matchers", m -> m.post("/orders")
        .named("urgent order").priority(2).header("x-tenant", "t-1").query("dryRun", "true")
        .bodyContains("urgent").body("/customerId", 123).body("/note", Match.contains("urgent"))
        .body("/reference", Match.matches("ord-[0-9]+"))
        .body("/total", Match.near(9.99)).body("/rate", Match.near(0.5, 0.01)).replyStatus(204));
  }

  @Test
  void plainErrorTakesOneOfMessageOrJson() throws Exception {
    // [CLIENT-105, CLIENT-109]
    assertPayload("{\"method\":\"POST\",\"path\":\"/o\",\"priority\":1,\"reply\":{\"kind\":\"raw\",\"status\":409,\"body\":{\"code\":\"taken\"},\"headers\":{\"retry-after\":\"2\"},\"delayMs\":5}}",
        m -> m.post("/o").replyError(409, e -> e.json(Map.of("code", "taken"))
            .retryAfter(Duration.ofMillis(1500)).delay(Duration.ofMillis(5))));
    assertPayload("{\"method\":\"GET\",\"path\":\"/ws\",\"priority\":1,\"reply\":{\"kind\":\"raw\",\"status\":401,\"body\":\"no\",\"contentType\":\"text/plain\",\"headers\":{\"x-a\":\"b\"}}}",
        m -> m.webSocket("/ws").replyHeader("x-a", "b").replyError(401, "no"));
    List<Consumer<PlainStub.HttpError>> rejected = List.of(
        e -> {}, e -> e.message("a").json(1), e -> e.json(1).message("a"), e -> e.message("a").retryAfter(Duration.ofMillis(-1)));
    for (var error : rejected) {
      assertThatThrownBy(() -> sent(m -> m.post("/o").replyError(500, error)))
          .isInstanceOf(IllegalArgumentException.class);
    }
    assertThatThrownBy(() -> sent(m -> m.post("/o").replyError(200, "fine")))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void delayIsSentOnce() throws Exception {
    // [CLIENT-102]
    var sent = sent(m -> m.openai().chat().replyText("x", r -> r.delay(Duration.ofMillis(5)).delay(Duration.ofMillis(10))));
    assertThat(sent.get(0)).containsOnlyOnce("delayMs").contains("\"delayMs\":10");
  }

  @Test
  void repliesRejectValuesJsonCannotHoldAndBodiesOnEmptyStatuses() {
    // [CLIENT-109]
    var rejected = List.<Consumer<MokksyClient>>of(
        m -> m.openai().chat().reply(r -> r.toolCall("t", Map.of("n", Double.NaN))),
        m -> m.mcp().replyResult(Map.of("n", Double.POSITIVE_INFINITY)),
        m -> m.stream("/s").replyScript(new StreamScript().send(Double.NaN)),
        m -> m.get("/x").replyJson(Double.NaN),
        m -> m.get("/x").replyJson(Map.of(), r -> r.status(204)),
        m -> m.get("/x").replyStatus(600));
    for (var reply : rejected) {
      assertThatThrownBy(() -> sent(reply)).isInstanceOf(IllegalArgumentException.class);
    }
  }

  @Test
  void trailingOptionsReachTheReply() throws Exception {
    // [CLIENT-102]
    var delay = Duration.ofMillis(5);
    var sent = sent(m -> {
      m.get("/a").replyText("a", r -> r.delay(delay));
      m.get("/a").replyStatus(204, r -> r.delay(delay));
      m.stream("/s").replyScript(new StreamScript(), r -> r.delay(delay));
      m.stream("/s").replyLive(r -> r.delay(delay));
      m.webSocket("/w").onOpen().reply(new StreamScript(), r -> r.delay(delay));
      m.webSocket("/w").onMessage().reply(new StreamScript(), r -> r.delay(delay));
      m.openai().embeddings().replyEmbeddings(List.of(new float[] {1}), r -> r.delay(delay));
      m.gemini().embedContent().replyEmbeddings(List.of(new float[] {1}), r -> r.delay(delay));
      m.gemini().countTokens().reply(1, r -> r.delay(delay));
      m.openai().moderations().reply(r -> r.flagged(true).delay(delay));
      m.openai().chat().replyError(500, "x", r -> r.delay(delay));
      m.ollama().generate().replyError(500, "x", r -> r.delay(delay));
      m.mcp().replyResult(1, r -> r.delay(delay));
      m.mcp().replyResultAsSse(1, r -> r.delay(delay));
      m.mcp().replyToolText("x", r -> r.delay(delay));
      m.mcp().replyRpcError(1, "x", r -> r.delay(delay));
      m.a2a().replyResult(1, r -> r.delay(delay).responseId(7));
      m.a2a().replyRpcError(1, "x", r -> r.delay(delay));
      m.a2a().replyEvents(List.of(), r -> r.delay(delay));
    });
    assertThat(sent).hasSize(19).allSatisfy(payload -> assertThat(payload).contains("\"delayMs\":5"));
  }

  @Test
  void nullCloseReasonAndResponseIdAreLeftOut() throws Exception {
    // [CLIENT-66, SRV-144]
    var script = new StreamScript().close(1000, null);
    assertPayload("{\"method\":\"GET\",\"path\":\"/ws\",\"reply\":{\"kind\":\"websocket\",\"open\":[{\"action\":\"close\",\"code\":1000}]}}",
        m -> m.webSocket("/ws").onOpen().reply(script));
    assertPayload("{\"method\":\"POST\",\"path\":\"/\",\"reply\":{\"kind\":\"a2a.result\",\"result\":1}}",
        m -> m.a2a().replyResult(1, r -> r.responseId(null)));
  }

  @Test
  void anEmptyGenerateReplyAsksOnlyForText() {
    // [CLIENT-109]
    assertThatThrownBy(() -> sent(m -> m.ollama().generate().reply(r -> {})))
        .isInstanceOf(IllegalArgumentException.class).hasMessage("Reply needs text");
  }

  @Test
  void scriptRejectsInvalidDelays() {
    // [CLIENT-66, SRV-144]
    assertThatThrownBy(() -> new StreamScript().send("a", Duration.ofMillis(-1)))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> new StreamScript().send("a", Duration.ofNanos(1)))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void geminiCountTokensFixture() throws Exception {
    // [CLIENT-66, GEMINI-10, CLIENT-117]
    assertSends("gemini-count-tokens", m -> m.gemini().countTokens().model("gemini-2.0-flash").reply(42, 7));
  }

  @Test
  void websocketMessageFixture() throws Exception {
    // [CLIENT-66, CLIENT-114]
    assertSends("websocket-message", m -> m.webSocket("/realtime").onMessage().body("/type", "ping")
        .reply(new StreamScript().send(Map.of("type", "pong"))));
  }

  @Test
  void liveStreamFixture() throws Exception {
    // [CLIENT-66, CLIENT-100]
    assertSends("live-stream", m -> m.stream("/live").framing(StreamStub.Framing.NDJSON).replyLive());
  }

  @Test
  void openaiEmbeddingsFixture() throws Exception {
    // [CLIENT-66, CLIENT-100]
    assertSends("openai-embeddings",
        m -> m.openai().embeddings().model("text-embedding-3-small").replyEmbeddings(new float[] {0.5f, 0.25f}));
  }

  @Test
  void openaiModerationFixture() throws Exception {
    // [CLIENT-66, CLIENT-117]
    assertSends("openai-moderation", m -> m.openai().moderations().reply(r -> r.flagged(true).category("violence", 0.5)));
  }

  @Test
  void singleValuedShortcutsReplaceTheEarlierOne() throws Exception {
    // [CLIENT-68, CLIENT-93, CLIENT-123]
    var sent = sent(m -> {
      m.openai().chat().body("/model", "raw").model("a").temperature(0.1).topP(0.2).maxOutputTokens(1).seed(1)
          .userMessageContains("x").model("b").temperature(0.3).topP(0.4).maxOutputTokens(2).seed(2)
          .userMessageContains("y").replyText("ok");
      m.anthropic().messages().topK(1).userId("u1").topK(2).userId("u2").replyText("ok");
      m.ollama().generate().topK(1).seed(1).topK(2).seed(2).replyText("ok");
      m.gemini().embedContent().taskType("A").outputDimensionality(1).taskType("B").outputDimensionality(2)
          .replyEmbeddings(new float[] {1});
      m.mcp().method("a").toolName("t").resourceUri("r").method("b").promptName("p").resourceUri("s").replyResult(1);
      m.a2a().method("a").method("b").replyResult(1);
      m.ollama().chat().topK(1).seed(1).topK(2).seed(2).replyText("ok");
      m.openai().embeddings().model("a").model("b").replyEmbeddings(new float[] {1});
    });
    var values = sent.stream().map(stub -> JsonParser.parseString(stub).getAsJsonObject().getAsJsonArray("match")
        .asList().stream().map(e -> e.getAsJsonObject())
        .filter(c -> !c.get("path").getAsString().equals("/stream"))
        .map(c -> (c.has("equals") ? c.get("equals") : c.has("near") ? c.get("near") : c.get("contains")).getAsString())
        .toList()).toList();
    assertThat(values).containsExactly(
        List.of("raw", "b", "0.3", "0.4", "2", "2", "x", "y"), List.of("2", "u2"), List.of("2", "2"),
        List.of("B", "2"), List.of("b", "p", "s"), List.of("b"), List.of("2", "2"), List.of("b"));
  }

  @Test
  void agentCardTakesANativeValue() throws Exception {
    // [CLIENT-25, CLIENT-97, CLIENT-124]
    assertPayload("{\"method\":\"GET\",\"path\":\"/.well-known/agent-card.json\",\"reply\":{\"kind\":\"raw\",\"body\":\"{\\\"name\\\":\\\"a\\\"}\"}}",
        m -> m.agentCard(Map.of("name", "a")));
    for (Object card : new Object[] {"{\"name\":\"a\"}", List.of(), Map.of("x", Double.NaN), Map.of("x", Double.NEGATIVE_INFINITY), 5,
        com.google.gson.JsonParser.parseString("[1]"), nanObject()}) {
      assertThatThrownBy(() -> sent(m -> m.agentCard(card))).isInstanceOf(IllegalArgumentException.class);
    }
  }

  private static com.google.gson.JsonObject nanObject() {
    var object = new com.google.gson.JsonObject();
    object.addProperty("x", Double.NaN);
    return object;
  }

  @Test
  void geminiUsageCountsAreWholeAndNotNegative() {
    // [CLIENT-109, GEMINI-10]
    for (Number count : new Number[] {-1, 1.5, Double.NaN}) {
      assertThatThrownBy(() -> sent(m -> m.gemini().generateContent()
          .replyText("x", r -> r.usage(Map.of("promptTokenCount", count)))))
          .isInstanceOf(IllegalArgumentException.class);
    }
  }

  @Test
  void negativeAwaitTimeoutsAreRejected() {
    // [CLIENT-109]
    assertThatThrownBy(() -> sent(m -> m.stream("/p").replyLive().awaitConnection(Duration.ofSeconds(-1))))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void aRefusedStreamListingSaysSo() {
    // [CLIENT-109]
    assertThatThrownBy(() -> withAdmin(500, "boom",
        m -> new LiveStub<>(m, "s1", null, id -> id).awaitConnection(Duration.ofSeconds(1))))
        .isInstanceOf(IllegalStateException.class).hasMessage("Cannot list streams: 500 boom");
  }

  @Test
  void unmatchedStubsAreListedOneByOne() throws Exception {
    // [CLIENT-34]
    var stubs = "[{\"id\":\"s1\",\"name\":\"n\",\"method\":\"GET\",\"path\":\"/a\",\"matchCount\": 0},"
        + "{\"id\":\"s2\",\"path\":\"/b\",\"matchCount\":2},{\"id\":\"s3\",\"path\":\"/c\",\"matchCount\":0}]";
    assertThatThrownBy(() -> withAdmin(200, stubs, MokksyClient::verifyNoUnmatchedStubs))
        .isInstanceOf(AssertionError.class)
        .hasMessage("Stubs that matched no request:\n  s1 (n) GET /a\n  s3  /c");
    assertThatThrownBy(() -> withAdmin(500, "boom", MokksyClient::verifyNoUnmatchedStubs))
        .isInstanceOf(IllegalStateException.class);
  }

  @Test
  void aScopeWhoseResetFailedCanBeClosedAgain() throws Exception {
    // [CLIENT-110]
    var resets = new java.util.concurrent.atomic.AtomicInteger();
    var http = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    http.createContext("/", exchange -> {
      var status = exchange.getRequestURI().getPath().equals("/__mokksy/reset") && resets.getAndIncrement() == 0
          ? 500 : 200;
      exchange.sendResponseHeaders(status, -1);
      exchange.close();
    });
    http.start();
    try (var mokksy = Mokksy.connect("http://127.0.0.1:" + http.getAddress().getPort())) {
      var scope = mokksy.scope();
      scope.get("/forgotten");
      assertThatThrownBy(scope::close).hasMessageContaining("Reset failed");
      assertThatThrownBy(scope::close)
          .hasMessageStartingWith("Unfinished stub: a builder was neither extended nor answered, created\n  ");
    } finally {
      http.stop(0);
    }
  }

  @Test
  void aWebSocketCloseCodeNeedsNoReason() throws Exception {
    // [CLIENT-115]
    var bodies = new ArrayList<String>();
    var http = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    http.createContext("/", exchange -> {
      var path = exchange.getRequestURI().getPath();
      if (path.endsWith("/commands")) bodies.add(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
      var body = (path.equals("/__mokksy/streams") ? "[{\"id\":\"c1\",\"stubId\":\"s1\"}]" : "").getBytes(StandardCharsets.UTF_8);
      exchange.sendResponseHeaders(path.endsWith("/commands") ? 204 : 200, path.endsWith("/commands") ? -1 : body.length);
      if (!path.endsWith("/commands")) exchange.getResponseBody().write(body);
      exchange.close();
    });
    http.start();
    try (var mokksy = Mokksy.connect("http://127.0.0.1:" + http.getAddress().getPort())) {
      new LiveStub<>(mokksy, "s1", null, id -> new WebSocketConnection(mokksy, id))
          .awaitConnection(Duration.ofSeconds(1)).close(1000, null);
    } finally {
      http.stop(0);
    }
    assertThat(bodies).containsExactly("{\"action\":\"close\",\"code\":1000}");
  }

  /** Runs {@code call} against a server whose admin answers, the health check apart, are all the given one. */
  private static void withAdmin(int status, String reply, Consumer<MokksyClient> call) throws Exception {
    var http = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    http.createContext("/", exchange -> {
      var health = exchange.getRequestURI().getPath().equals("/__mokksy/health");
      var body = (health ? "ok" : reply).getBytes(StandardCharsets.UTF_8);
      exchange.sendResponseHeaders(health ? 200 : status, body.length);
      exchange.getResponseBody().write(body);
      exchange.close();
    });
    http.start();
    try (var mokksy = Mokksy.connect("http://127.0.0.1:" + http.getAddress().getPort())) {
      call.accept(mokksy);
    } finally {
      http.stop(0);
    }
  }

  @Test
  void httpGetRaw() throws Exception {
    // [CLIENT-66]
    assertSends("http-get-raw", m -> m.get("/hello").replyText("hello"));
  }
}
