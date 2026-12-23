package dev.mokksy.client;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.openai.client.okhttp.OpenAIOkHttpClient;
import com.openai.errors.NotFoundException;
import com.openai.models.chat.completions.ChatCompletionCreateParams;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;

class ScopeTest {
  static MokksyServer mokksy;

  @BeforeAll
  static void start() {
    mokksy = MokksyServer.shared();
  }

  @AfterAll
  static void stop() {
    if (mokksy != null) mokksy.close();
  }

  private static String ask(MokksyServer server, String question) {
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
    // [CLIENT-30, CLIENT-31]
    try (var scope = mokksy.scope()) {
      var weather = scope.openai().chat().userMessageContains("weather").replyText("Sunny");
      var other = scope.openai().chat().userMessageContains("time").replyText("Noon");

      ask(scope, "weather in Tallinn");

      var received = new ObjectMapper().readTree(weather.requests());
      assertThat(received).hasSize(1);
      assertThat(received.at("/0/body/messages/0/content").asText()).isEqualTo("weather in Tallinn");
      assertThat(other.matchCount()).isZero();
      assertThat(weather.remove()).isTrue();
      assertThatThrownBy(() -> ask(scope, "weather again")).isInstanceOf(NotFoundException.class);
    }
  }

  @Test
  void explicitIdRoundTripsThroughRegistrationAndScopedRemoval() throws Exception {
    // [CLIENT-33]
    var json = new ObjectMapper();
    var id = "team/a +?#%\"雪";
    try (var owner = mokksy.scope(); var other = mokksy.scope()) {
      var stub = json.createObjectNode().put("id", id).put("path", "/example");
      stub.putObject("respond").put("kind", "raw").put("body", "ok");
      assertThat(owner.register(json.writeValueAsString(stub))).isEqualTo(id);
      assertThat(other.removeStub(id)).isFalse();
      assertThat(owner.removeStub(id)).isTrue();
    }
  }

  @Test
  @org.junit.jupiter.api.Timeout(10)
  void pollingDeadlineIncludesAStalledResponseBody() throws Exception {
    // [CLIENT-62]
    var http = com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1", 0), 0);
    var release = new java.util.concurrent.CountDownLatch(1);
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
    try (var client = MokksyServer.connect("http://127.0.0.1:" + http.getAddress().getPort())) {
      assertThatThrownBy(() -> client.awaitLiveStream("/events", Duration.ofMillis(200)))
          .isInstanceOf(IllegalStateException.class).hasMessageContaining("No live stream opened");
    } finally {
      release.countDown();
      http.stop(0);
    }
  }

  @org.junit.jupiter.params.ParameterizedTest
  @org.junit.jupiter.params.provider.EnumSource(HttpStub.Method.class)
  void genericStubMatchesTheRegisteredMethod(HttpStub.Method method) throws Exception {
    // [CLIENT-26, SRV-72]
    try (var scope = mokksy.scope()) {
      var stub = scope.stub(method, "/items")
          .reply(new HttpStub.BodyStatus(201), "created", "text/plain", java.util.Map.of("Location", "/items/42"));
      var uri = java.net.URI.create(scope.baseUrl() + "/items");
      var http = java.net.http.HttpClient.newHttpClient();
      var request = java.net.http.HttpRequest.newBuilder(uri)
          .method(method.name(), java.net.http.HttpRequest.BodyPublishers.noBody()).build();
      var reply = http.send(request, java.net.http.HttpResponse.BodyHandlers.ofString());
      assertThat(reply.statusCode()).isEqualTo(201);
      assertThat(reply.headers().firstValue("location")).contains("/items/42");
      assertThat(reply.headers().firstValue("content-type")).contains("text/plain");
      assertThat(reply.body()).isEqualTo(method == HttpStub.Method.HEAD ? "" : "created");
      var wrongMethod = java.net.http.HttpRequest.newBuilder(uri)
          .method(method == HttpStub.Method.POST ? "GET" : "POST", java.net.http.HttpRequest.BodyPublishers.noBody()).build();
      assertThat(http.send(wrongMethod, java.net.http.HttpResponse.BodyHandlers.discarding()).statusCode()).isEqualTo(404);
      assertThat(stub.matchCount()).isEqualTo(1);
      assertThat(stub.remove()).isTrue();
    }
  }

  @Test
  void replyJsonSendsTheStatusBodyAndAddedHeaders() throws Exception {
    // [JAVA-15]
    try (var scope = mokksy.scope()) {
      scope.stub(HttpStub.Method.GET, "/items").replyHeader("Location", "/items/42").replyJson(201, "{\"id\":\"42\"}");
      var request = java.net.http.HttpRequest.newBuilder(java.net.URI.create(scope.baseUrl() + "/items")).build();
      var reply = java.net.http.HttpClient.newHttpClient().send(request, java.net.http.HttpResponse.BodyHandlers.ofString());
      assertThat(reply.statusCode()).isEqualTo(201);
      assertThat(reply.headers().firstValue("content-type")).contains("application/json");
      assertThat(reply.headers().firstValue("location")).contains("/items/42");
      assertThat(reply.body()).isEqualTo("{\"id\":\"42\"}");
    }
  }

  @Test
  void contentlessStatusesCannotBeUsedForBodyReplies() {
    // [CLIENT-26]
    for (int status : new int[]{199, 204, 205, 304, 600}) {
      assertThatThrownBy(() -> new HttpStub.BodyStatus(status)).isInstanceOf(IllegalArgumentException.class);
    }
  }

  @Test
  void scopeVerificationIgnoresSharedStubs() {
    // [CLIENT-41]
    try (var local = MokksyServer.start(); var scope = local.scope()) {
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
      scope.stream("/events").replyLive();
      var request = java.net.http.HttpRequest.newBuilder(java.net.URI.create(scope.baseUrl() + "/events"))
          .POST(java.net.http.HttpRequest.BodyPublishers.noBody()).build();
      var response = java.net.http.HttpClient.newHttpClient()
          .sendAsync(request, java.net.http.HttpResponse.BodyHandlers.ofLines());

      var live = scope.awaitLiveStream("/events", Duration.ofSeconds(5));
      live.chunk("hello");
      live.close();

      assertThat(response.get().body().toList()).containsAll(List.of("data: hello"));
    }
  }

  @Test
  void replyErrorUsesTheGivenStatusBodyAndContentType() throws Exception {
    // [CLIENT-23]
    try (var scope = mokksy.scope()) {
      scope.stream("/broken").replyError(418, "short and stout", "text/plain");

      var request = java.net.http.HttpRequest.newBuilder(java.net.URI.create(scope.baseUrl() + "/broken"))
          .POST(java.net.http.HttpRequest.BodyPublishers.noBody()).build();
      var reply = java.net.http.HttpClient.newHttpClient().send(request, java.net.http.HttpResponse.BodyHandlers.ofString());

      assertThat(reply.statusCode()).isEqualTo(418);
      assertThat(reply.body()).isEqualTo("short and stout");
      assertThat(reply.headers().firstValue("content-type")).contains("text/plain");
    }
  }

  @Test
  void removingAGoneStubReturnsFalse() {
    // [CLIENT-32]
    try (var scope = mokksy.scope()) {
      var stub = scope.openai().chat().model("gpt-" + java.util.UUID.randomUUID()).replyText("x");

      assertThat(stub.remove()).isTrue();
      assertThat(stub.remove()).isFalse();
    }
  }

  @Test
  void closingAScopeRemovesItsStubsAndLeavesTheServerRunning() throws Exception {
    // [CLIENT-51]
    var model = "gpt-" + java.util.UUID.randomUUID();
    var scope = mokksy.scope();
    var stub = scope.openai().chat().model(model).replyText("x");

    scope.close();

    assertThat(stub.remove()).isFalse();
    var health = java.net.http.HttpRequest.newBuilder(java.net.URI.create(mokksy.baseUrl() + "/__mokksy/health")).build();
    var response = java.net.http.HttpClient.newHttpClient().send(health, java.net.http.HttpResponse.BodyHandlers.discarding());
    assertThat(response.statusCode()).isEqualTo(200);
  }
}
