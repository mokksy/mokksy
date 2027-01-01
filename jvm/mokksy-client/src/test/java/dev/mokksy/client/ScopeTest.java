package dev.mokksy.client;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.openai.client.okhttp.OpenAIOkHttpClient;
import com.openai.errors.NotFoundException;
import com.openai.models.chat.completions.ChatCompletionCreateParams;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class ScopeTest {
  static Mokksy mokksy;

  @BeforeAll
  static void start() {
    mokksy = Mokksy.shared();
  }

  @AfterAll
  static void stop() {
    if (mokksy != null) mokksy.close();
  }

  private static String ask(MokksyClient server, String question) {
    var client = OpenAIOkHttpClient.builder().apiKey("x").baseUrl(server.baseUrl() + "/v1").maxRetries(0).build();
    var params = ChatCompletionCreateParams.builder().model("gpt-6-luna").addUserMessage(question).build();
    return client.chat().completions().create(params).choicesOrThrow().get(0).messageOrThrow().content().orElseThrow();
  }

  /** Every repetition registers the same matchers, and they run in parallel. */
  @RepeatedTest(8)
  void parallelTestsWithIdenticalStubsGetTheirOwnReplies() {
    // [CLIENT-50, CLIENT-12]
    try (var scope = mokksy.scope()) {
      var reply = "reply of " + scope.baseUrl();
      var stub = scope.openai().chat().model("gpt-6-luna").replyText(reply);

      assertThat(ask(scope, "hi")).isEqualTo(reply);
      assertThat(stub.matchCount()).isEqualTo(1);
      scope.verifyNoUnexpectedRequests();
      scope.verifyNoUnmatchedStubs();
    }
  }

  @Test
  void anUnexpectedRequestFailsOnlyItsOwnScope() {
    // [CLIENT-40, CLIENT-50]
    try (var noisy = mokksy.scope(); var quiet = mokksy.scope()) {
      assertThatThrownBy(() -> ask(noisy, "nobody expects this")).isInstanceOf(NotFoundException.class);

      quiet.verifyNoUnexpectedRequests();
      assertThatThrownBy(noisy::verifyNoUnexpectedRequests).isInstanceOf(AssertionError.class);
    }
  }

  @Test
  void aStubShowsWhatItReceived() throws Exception {
    // [CLIENT-30, CLIENT-31, CLIENT-35]
    try (var scope = mokksy.scope()) {
      var weather = scope.openai().chat().userMessageContains("weather").replyText("Sunny");
      var other = scope.openai().chat().userMessageContains("time").replyText("Noon");

      ask(scope, "weather in Tallinn");

      var received = weather.requests();
      assertThat(received).hasSize(1);
      assertThat(received.get(0).body("/messages/0/content")).isEqualTo("weather in Tallinn");
      assertThat(other.matchCount()).isZero();
      assertThat(weather.remove()).isTrue();
      assertThatThrownBy(() -> ask(scope, "weather again")).isInstanceOf(NotFoundException.class);
    }
  }

  @Test
  void explicitIdRoundTripsThroughRegistrationAndScopedRemoval() throws Exception {
    // [CLIENT-33, CLIENT-22]
    var json = new ObjectMapper();
    var id = "team/a +?#%\"雪";
    try (var owner = mokksy.scope(); var other = mokksy.scope()) {
      var stub = json.createObjectNode().put("id", id).put("path", "/example");
      stub.putObject("reply").put("kind", "raw").put("body", "ok");
      assertThat(owner.register(json.writeValueAsString(stub)).id()).isEqualTo(id);
      assertThat(other.removeStub(id)).isFalse();
      assertThat(owner.removeStub(id)).isTrue();
    }
  }

  @Test
  @Timeout(10)
  void pollingDeadlineIncludesAStalledResponseBody() throws Exception {
    // [CLIENT-62]
    var http = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    var release = new CountDownLatch(1);
    http.createContext("/__mokksy/health", exchange -> {
      exchange.sendResponseHeaders(200, -1);
      exchange.close();
    });
    http.createContext("/__mokksy/streams", exchange -> {
      exchange.sendResponseHeaders(200, 0);
      try {
        release.await();
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
      } finally {
        exchange.close();
      }
    });
    http.start();
    try (var client = Mokksy.connect("http://127.0.0.1:" + http.getAddress().getPort())) {
      var stub = new LiveStub<>(client, "s1", null, id -> id);
      assertThatThrownBy(() -> stub.awaitConnection(Duration.ofMillis(200)))
          .isInstanceOf(IllegalStateException.class).hasMessageContaining("No connection of stub");
    } finally {
      release.countDown();
      http.stop(0);
    }
  }

  @ParameterizedTest
  @EnumSource(HttpStub.Method.class)
  void genericStubMatchesTheRegisteredMethod(HttpStub.Method method) throws Exception {
    // [CLIENT-26, SRV-72]
    try (var scope = mokksy.scope()) {
      var route = switch (method) {
        case GET -> scope.get("/items");
        case POST -> scope.post("/items");
        case PUT -> scope.put("/items");
        case PATCH -> scope.patch("/items");
        case DELETE -> scope.delete("/items");
        case HEAD -> scope.head("/items");
        case OPTIONS -> scope.options("/items");
      };
      var stub = route
          .reply(r -> r.status(201).body("created").header("content-type", "text/plain").header("Location", "/items/42"));
      var uri = URI.create(scope.baseUrl() + "/items");
      var http = HttpClient.newHttpClient();
      var request = HttpRequest.newBuilder(uri)
          .method(method.name(), HttpRequest.BodyPublishers.noBody()).build();
      var reply = http.send(request, HttpResponse.BodyHandlers.ofString());
      assertThat(reply.statusCode()).isEqualTo(201);
      assertThat(reply.headers().firstValue("location")).contains("/items/42");
      assertThat(reply.headers().firstValue("content-type")).contains("text/plain");
      assertThat(reply.body()).isEqualTo(method == HttpStub.Method.HEAD ? "" : "created");
      var wrongMethod = HttpRequest.newBuilder(uri)
          .method(method == HttpStub.Method.POST ? "GET" : "POST", HttpRequest.BodyPublishers.noBody()).build();
      assertThat(http.send(wrongMethod, HttpResponse.BodyHandlers.discarding()).statusCode()).isEqualTo(404);
      assertThat(stub.matchCount()).isEqualTo(1);
      assertThat(stub.remove()).isTrue();
    }
  }

  @Test
  void replyJsonSendsTheStatusBodyAndAddedHeaders() throws Exception {
    // [JAVA-15, CLIENT-100]
    try (var scope = mokksy.scope()) {
      scope.get("/items").replyJson(Map.of("id", "42"), r -> r.status(201).header("Location", "/items/42"));
      var request = HttpRequest.newBuilder(URI.create(scope.baseUrl() + "/items")).build();
      var reply = HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.ofString());
      assertThat(reply.statusCode()).isEqualTo(201);
      assertThat(reply.headers().firstValue("content-type")).contains("application/json");
      assertThat(reply.headers().firstValue("location")).contains("/items/42");
      assertThat(reply.body()).isEqualTo("{\"id\":\"42\"}");
    }
  }

  @Test
  void replyJsonSendsAQuotedJsonString() throws Exception {
    // [CLIENT-100]
    try (var scope = mokksy.scope()) {
      scope.get("/value").replyJson("hello");
      var request = HttpRequest.newBuilder(URI.create(scope.baseUrl() + "/value")).build();
      var reply = HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.ofString());
      assertThat(reply.body()).isEqualTo("\"hello\"");
    }
  }

  @Test
  void verifiesMinimumAndZeroRequestCounts() throws Exception {
    // [CLIENT-107]
    try (var scope = mokksy.scope()) {
      var stub = scope.get("/verify").replyText("ok");
      stub.verifyNever();
      assertThatThrownBy(() -> stub.verifyAtLeast(1)).isInstanceOf(AssertionError.class)
          .hasMessageContaining("expected at least 1");
      var request = HttpRequest.newBuilder(URI.create(scope.baseUrl() + "/verify")).build();
      HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.discarding());
      stub.verifyAtLeast(1);
      assertThatThrownBy(stub::verifyNever).isInstanceOf(AssertionError.class);
      assertThatThrownBy(() -> stub.verifyAtLeast(-1)).isInstanceOf(IllegalArgumentException.class);
    }
  }

  @Test
  void unfinishedBuilderFailsAfterScopeReset() {
    // [CLIENT-110, CLIENT-111]
    var scope = mokksy.scope();
    var stub = scope.get("/registered").replyText("ok");
    scope.get("/abandoned");
    assertThatThrownBy(scope::close).isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("Unfinished stub: a builder").hasMessageContaining("ScopeTest.java");
    assertThat(stub.remove()).isFalse();
    scope.close(); // closing again does nothing
  }

  @Test
  void everyUnfinishedBuilderIsNamed() {
    // [CLIENT-111]
    var scope = mokksy.scope();
    scope.get("/first");
    scope.webSocket("/ws").onOpen();
    scope.webSocket("/ws").onMessage();

    assertThatThrownBy(scope::close).satisfies(e ->
        assertThat(e.getMessage().lines().filter(line -> line.contains("ScopeTest.java"))).hasSize(3));
  }

  @Test
  void anEarlierFailureKeepsTheUnfinishedBuilderAsSuppressed() {
    // [CLIENT-111]
    assertThatThrownBy(() -> {
      try (var scope = mokksy.scope()) {
        scope.get("/abandoned");
        throw new AssertionError("first");
      }
    }).hasMessage("first").satisfies(e ->
        assertThat(e.getSuppressed()).singleElement().satisfies(suppressed ->
            assertThat(suppressed).isInstanceOf(IllegalStateException.class).hasMessageContaining("ScopeTest.java")));
  }

  @Test
  void aReplyTheServerRejectsLeavesNothingUnfinished() {
    // [CLIENT-111]
    var scope = mokksy.scope();
    var script = new StreamScript().error("boom");
    assertThatThrownBy(() -> scope.webSocket("/ws").onOpen().reply(script)).isInstanceOf(IllegalStateException.class);
    assertThatThrownBy(() -> scope.webSocket("/ws").onMessage().reply(script)).isInstanceOf(IllegalStateException.class);
    scope.close();
  }

  @Test
  void aReplyTheClientRejectsLeavesTheBuilderUnfinished() {
    // [CLIENT-109, CLIENT-111]
    var scope = mokksy.scope();
    var chat = scope.openai().chat();
    assertThatThrownBy(() -> chat.reply(r -> {})).isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(scope::close).hasMessageContaining("Unfinished stub: a builder");
  }

  @Test
  void contentlessStatusesCannotBeUsedForBodyReplies() {
    // [CLIENT-26]
    for (int status : new int[]{199, 204, 205, 304, 600}) {
      assertThatThrownBy(() -> mokksy.get("/invalid").reply(r -> r.status(status).body("invalid"))).isInstanceOf(IllegalArgumentException.class);
    }
  }

  @Test
  void scopeVerificationIgnoresSharedStubs() {
    // [CLIENT-41]
    try (var local = Mokksy.start(); var scope = local.scope()) {
      local.stream("/unused-shared-stub").replyLive();
      scope.verifyNoUnmatchedStubs();
      assertThatThrownBy(local::verifyNoUnmatchedStubs).isInstanceOf(AssertionError.class);
    }
  }

  @Test
  void headerMatcherSeparatesClients() {
    // [CLIENT-21]
    try (var scope = mokksy.scope()) {
      scope.openai().chat().header("authorization", "Bearer a").replyText("for a");
      scope.openai().chat().header("authorization", "Bearer x").replyText("for x");

      assertThat(ask(scope, "hi")).isEqualTo("for x");
    }
  }

  @Test
  void liveStreamIsFoundWithinItsScope() throws Exception {
    // [CLIENT-61]
    try (var scope = mokksy.scope()) {
      var stub = scope.sse("/events").replyLive();
      var request = HttpRequest.newBuilder(URI.create(scope.baseUrl() + "/events"))
          .POST(HttpRequest.BodyPublishers.noBody()).build();
      var response = HttpClient.newHttpClient()
          .sendAsync(request, HttpResponse.BodyHandlers.ofLines());

      var live = stub.awaitConnection(Duration.ofSeconds(5));
      live.send("hello");
      live.close();

      assertThat(response.get().body().toList()).containsAll(List.of("data: hello"));
    }
  }

  @Test
  void replyErrorSendsTheGivenStatusAndTextMessage() throws Exception {
    // [CLIENT-23]
    try (var scope = mokksy.scope()) {
      scope.stream("/broken").replyError(418, "short and stout");

      var request = HttpRequest.newBuilder(URI.create(scope.baseUrl() + "/broken"))
          .POST(HttpRequest.BodyPublishers.noBody()).build();
      var reply = HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.ofString());

      assertThat(reply.statusCode()).isEqualTo(418);
      assertThat(reply.body()).isEqualTo("short and stout");
      assertThat(reply.headers().firstValue("content-type")).contains("text/plain");
    }
  }

  @Test
  void removingAGoneStubReturnsFalse() {
    // [CLIENT-32]
    try (var scope = mokksy.scope()) {
      var stub = scope.openai().chat().model("gpt-" + UUID.randomUUID()).replyText("x");

      assertThat(stub.remove()).isTrue();
      assertThat(stub.remove()).isFalse();
    }
  }

  @Test
  void closingAScopeRemovesItsStubsAndLeavesTheServerRunning() throws Exception {
    // [CLIENT-51]
    var model = "gpt-" + UUID.randomUUID();
    var scope = mokksy.scope();
    var stub = scope.openai().chat().model(model).replyText("x");

    scope.close();

    assertThat(stub.remove()).isFalse();
    var health = HttpRequest.newBuilder(URI.create(mokksy.baseUrl() + "/__mokksy/health")).build();
    var response = HttpClient.newHttpClient().send(health, HttpResponse.BodyHandlers.discarding());
    assertThat(response.statusCode()).isEqualTo(200);
  }
}
