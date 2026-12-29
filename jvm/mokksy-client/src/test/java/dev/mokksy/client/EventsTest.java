package dev.mokksy.client;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;

import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class EventsTest {
  static final HttpClient http = HttpClient.newHttpClient();
  static final Duration SHORT = Duration.ofMillis(100);
  static final Duration LONG = Duration.ofSeconds(5);

  MokksyServer mokksy;
  String pay;
  String ship;

  @BeforeEach
  void start() {
    mokksy = MokksyServer.shared().scope();
    pay = "/pay-" + UUID.randomUUID();
    ship = "/ship-" + UUID.randomUUID();
  }

  @AfterEach
  void stop() {
    mokksy.close();
  }

  private HttpRequest request(String path, String body) {
    return HttpRequest.newBuilder(URI.create(mokksy.baseUrl() + path)).POST(HttpRequest.BodyPublishers.ofString(body)).build();
  }

  private void post(String path, String body) throws Exception {
    http.send(request(path, body), HttpResponse.BodyHandlers.ofString());
  }

  @Test
  void eventsAreFilteredByPathStubMatchersAndPosition() throws Exception {
    // [CLIENT-80]
    var stub = mokksy.register("{\"path\":\"" + pay + "\",\"respond\":{\"kind\":\"raw\"}}");
    post(pay, "{\"amount\":10,\"note\":\"first order\"}");
    post(pay, "{\"amount\":20}");
    post(ship, "{}");

    var all = mokksy.events(EventQuery.any()).stream().filter(RequestEvent.class::isInstance).toList();
    assertThat(all).extracting(e -> e.request().path()).containsExactly(pay, pay, ship);
    assertThat(all.get(0).seq()).isLessThan(all.get(1).seq());
    assertThat(mokksy.events(EventQuery.request(pay).matchEquals("/amount", "20"))).extracting(Event::seq).containsExactly(all.get(1).seq());
    assertThat(mokksy.events(EventQuery.any().matchContains("/note", "first"))).extracting(Event::seq).containsExactly(all.get(0).seq());
    assertThat(mokksy.events(EventQuery.any().matchNear("/amount", 10))).extracting(Event::seq).containsExactly(all.get(0).seq());
    assertThat(mokksy.events(EventQuery.any().stub(stub))).extracting(Event::type)
        .containsExactly("request", "response", "request", "response");
    assertThat(mokksy.events(EventQuery.any().after(all.get(1))))
        .extracting(Event::seq)
        .contains(all.get(2).seq())
        .allSatisfy(seq -> assertThat(seq).isGreaterThan(all.get(1).seq()));
  }

  @Test
  void awaitEventReturnsALaterArrivalAndListsWhatCameOnTimeout() throws Exception {
    // [CLIENT-80]
    var sent = CompletableFuture.runAsync(() -> http.sendAsync(request(pay, "{}"), HttpResponse.BodyHandlers.ofString()).join(),
        CompletableFuture.delayedExecutor(100, TimeUnit.MILLISECONDS));
    assertThat(mokksy.awaitEvent(EventQuery.request(pay), LONG).request().path()).isEqualTo(pay);
    sent.join();

    assertThatThrownBy(() -> mokksy.awaitEvent(EventQuery.request(ship), SHORT))
        .isInstanceOf(AssertionError.class)
        .hasMessageContaining("No event request " + ship)
        .hasMessageContaining("POST " + pay);
  }

  @Test
  void countsAndAbsenceAreVerified() throws Exception {
    // [CLIENT-81]
    post(pay, "{}");

    mokksy.verifyEvents(EventQuery.request(pay), 1);
    mokksy.verifyNoEvents(EventQuery.request(ship), SHORT);
    assertThatThrownBy(() -> mokksy.verifyEvents(EventQuery.request(pay), 2))
        .isInstanceOf(AssertionError.class)
        .hasMessageContaining("expected 2, found 1");
    assertThatThrownBy(() -> mokksy.verifyNoEvents(EventQuery.request(pay), SHORT))
        .isInstanceOf(AssertionError.class)
        .hasMessageContaining("POST " + pay);
  }

  /** A server whose event queries report a drop and no event, or stall. */
  private static HttpServer eventsServer(AtomicInteger queries,
      CountDownLatch stall) throws Exception {
    var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    server.createContext("/", exchange -> {
      var path = exchange.getRequestURI().getPath();
      var body = "[]";
      var status = 200;
      if (path.equals("/__mokksy/stubs")) {
        status = 201;
        body = "{\"id\":\"s\"}";
      }
      exchange.getResponseHeaders().add("x-mokksy-count", "0");
      var stalled = stall != null && (path.equals("/__mokksy/events/query") || path.equals("/__mokksy/unmatched"));
      if (path.equals("/__mokksy/events/query")) {
        // the third query finds the event
        if (queries.incrementAndGet() == 3) {
          body = "[{\"seq\":9,\"exchange\":9,\"type\":\"request\",\"method\":\"POST\",\"path\":\"/late\",\"headers\":{},"
              + "\"timestampMs\":1,\"body\":null}]";
        }
        exchange.getResponseHeaders().add("Mokksy-Journal-Last-Seq", "8");
        exchange.getResponseHeaders().add("Mokksy-Journal-Dropped-Through", "4");
      }
      var bytes = body.getBytes(StandardCharsets.UTF_8);
      exchange.sendResponseHeaders(status, bytes.length);
      if (stalled) {
        // headers arrive, the body does not
        exchange.getResponseBody().flush();
        try {
          stall.await();
        } catch (InterruptedException e) {
          Thread.currentThread().interrupt();
        }
      }
      exchange.getResponseBody().write(bytes);
      exchange.close();
    });
    server.start();
    return server;
  }

  @Test
  void droppedEventsFailCountsButNotWaiting() throws Exception {
    // [CLIENT-80, CLIENT-81]
    var server = eventsServer(new AtomicInteger(), null);
    try (var client = MokksyServer.connect("http://127.0.0.1:" + server.getAddress().getPort())) {
      assertThat(client.awaitEvent(EventQuery.any(), LONG).seq()).isEqualTo(9);
      assertThatThrownBy(() -> client.verifyNoEvents(EventQuery.any(), SHORT))
          .isInstanceOf(AssertionError.class)
          .hasMessageContaining("#4 were dropped");
      assertThatThrownBy(() -> client.verifyEvents(EventQuery.any(), 0))
          .isInstanceOf(AssertionError.class)
          .hasMessageContaining("#4 were dropped");
    } finally {
      server.stop(0);
    }
  }

  @Test
  void aStalledServerFailsAWaitInsteadOfHangingIt() throws Exception {
    // [CLIENT-80, CLIENT-81, CLIENT-82]
    var release = new CountDownLatch(1);
    var server = eventsServer(new AtomicInteger(), release);
    try (var client = MokksyServer.connect("http://127.0.0.1:" + server.getAddress().getPort())) {
      var started = System.nanoTime();
      assertThatThrownBy(() -> client.awaitEvent(EventQuery.any(), SHORT)).isInstanceOf(AssertionError.class);
      assertThatThrownBy(() -> client.verifyNoEvents(EventQuery.any(), SHORT)).isInstanceOf(AssertionError.class);
      assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(LONG);
    } finally {
      release.countDown();
      server.stop(0);
    }
  }

  @Test
  void aSlowServerCannotStretchAWaitPastASecondAfterItsTimeout() throws Exception {
    // [CLIENT-80, CLIENT-81]
    var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    server.createContext("/", exchange -> {
      if (exchange.getRequestURI().getPath().equals("/__mokksy/events/query")) {
        try {
          Thread.sleep(600);
        } catch (InterruptedException e) {
          Thread.currentThread().interrupt();
        }
        exchange.getResponseHeaders().add("Mokksy-Journal-Last-Seq", "0");
      }
      var bytes = "[]".getBytes(StandardCharsets.UTF_8);
      exchange.sendResponseHeaders(200, bytes.length);
      exchange.getResponseBody().write(bytes);
      exchange.close();
    });
    server.start();
    try (var client = MokksyServer.connect("http://127.0.0.1:" + server.getAddress().getPort())) {
      var bound = Duration.ofMillis(1500);
      var started = System.nanoTime();
      assertThatThrownBy(() -> client.awaitEvent(EventQuery.any(), SHORT)).isInstanceOf(AssertionError.class);
      assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(bound);
      started = System.nanoTime();
      assertThatThrownBy(() -> client.verifyNoEvents(EventQuery.any(), SHORT)).isInstanceOf(AssertionError.class);
      assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(bound);
    } finally {
      server.stop(0);
    }
  }

  @Test
  void aFailedLookupForTheMessageDoesNotReplaceTheAssertion() throws Exception {
    // [CLIENT-80, CLIENT-82]
    var queries = new AtomicInteger();
    var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    server.createContext("/", exchange -> {
      var status = switch (exchange.getRequestURI().getPath()) {
        case "/__mokksy/stubs" -> 201;
        case "/__mokksy/unmatched" -> 500;
        case "/__mokksy/events/query" -> queries.incrementAndGet() == 1 ? 200 : 500;
        default -> 200;
      };
      var bytes = (status == 201 ? "{\"id\":\"s\"}" : "[]").getBytes(StandardCharsets.UTF_8);
      exchange.getResponseHeaders().add("x-mokksy-count", "0");
      exchange.getResponseHeaders().add("Mokksy-Journal-Last-Seq", "0");
      exchange.sendResponseHeaders(status, bytes.length);
      exchange.getResponseBody().write(bytes);
      exchange.close();
    });
    server.start();
    try (var client = MokksyServer.connect("http://127.0.0.1:" + server.getAddress().getPort())) {
      assertThatThrownBy(() -> client.awaitEvent(EventQuery.any(), Duration.ZERO))
          .isInstanceOf(AssertionError.class)
          .hasMessageContaining("No event any event")
          .hasMessageContaining("could not be listed");
      var stub = client.register("{}");
      assertThatThrownBy(() -> stub.awaitRequests(1, Duration.ZERO))
          .isInstanceOf(AssertionError.class)
          .hasMessageContaining("expected 1; the unmatched requests could not be listed");
    } finally {
      server.stop(0);
    }
  }

  @Test
  void aStalledNearMissLookupStillReportsTheCount() throws Exception {
    // [CLIENT-82]
    var release = new CountDownLatch(1);
    var server = eventsServer(new AtomicInteger(), release);
    try (var client = MokksyServer.connect("http://127.0.0.1:" + server.getAddress().getPort())) {
      var stub = client.register("{}");
      assertThatThrownBy(() -> stub.awaitRequests(1, SHORT))
          .isInstanceOf(AssertionError.class)
          .hasMessageContaining("expected 1")
          .hasMessageContaining("could not be listed");
    } finally {
      release.countDown();
      server.stop(0);
    }
  }

  @Test
  void negativeDurationsAreRejected() {
    // [CLIENT-80, CLIENT-81]
    var negative = Duration.ofMillis(-1);
    assertThatThrownBy(() -> mokksy.awaitEvent(EventQuery.any(), negative)).isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> mokksy.verifyNoEvents(EventQuery.any(), negative)).isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void verifyNoEventsSeesOneArrivingInTheWindow() {
    // [CLIENT-81]
    var sent = http.sendAsync(request(pay, "{}"), HttpResponse.BodyHandlers.ofString());

    assertThatThrownBy(() -> mokksy.verifyNoEvents(EventQuery.request(pay), LONG)).isInstanceOf(AssertionError.class);
    sent.join();
  }

  @Test
  void orderIsVerified() throws Exception {
    // [CLIENT-81]
    post(pay, "{}");
    post(ship, "{}");

    mokksy.verifyOrder(EventQuery.request(pay), EventQuery.request(ship));
    assertThatThrownBy(() -> mokksy.verifyOrder(EventQuery.request(ship), EventQuery.request(pay)))
        .isInstanceOf(AssertionError.class)
        .hasMessageContaining("request " + pay);
  }

  @Test
  void typedQueriesReturnTheEventsOfAnExchange() throws Exception {
    // [CLIENT-88, CLIENT-89, CLIENT-90, CLIENT-92]
    mokksy.stub(HttpStub.Method.POST, pay).recordResponse(true).replyJson(202, "{\"ok\":true}");
    post(pay, "{\"amount\":10}");

    RequestEvent request = mokksy.awaitEvent(EventQuery.request(pay), LONG);
    ResponseEvent response = mokksy.awaitEvent(EventQuery.response().exchange(request).status(202), LONG);

    assertThat(response.status()).isEqualTo(202);
    assertThat(response.body("/ok", Boolean.class)).isTrue();
    assertThat(response.exchange()).isEqualTo(request.seq());
    assertThat(response.request()).isNull();
    assertThat(mokksy.events(EventQuery.any().exchange(request)))
        .hasExactlyElementsOfTypes(RequestEvent.class, ResponseEvent.class);
  }

  @Test
  void aWebhookReplyKeepsTheWebhookAsItsRequest() throws Exception {
    // [CLIENT-88, CLIENT-89]
    mokksy.register("{\"path\":\"" + pay + "\",\"respond\":{\"kind\":\"raw\"},\"then\":[{\"action\":\"webhook\",\"url\":\""
        + mokksy.baseUrl() + ship + "\"}]}");
    post(pay, "{}");

    var reply = mokksy.awaitEvent(EventQuery.webhookReply(), LONG);

    assertThat(reply.request().path()).isEqualTo(reply.path()).endsWith(ship);
  }

  @Test
  void aStreamedReplyHasChunksAndAnEnd() throws Exception {
    // [CLIENT-89, CLIENT-90, CLIENT-92]
    mokksy.stream(pay).recordResponse(true)
        .replyScript(new StreamScript().chunk("a").abort(Duration.ofMillis(10)));
    var sent = http.sendAsync(request(pay, "{}"), HttpResponse.BodyHandlers.ofString());

    ConnectionEvent close = mokksy.awaitEvent(EventQuery.connectionClosed().path(pay), LONG);
    MessageEvent chunk = mokksy.awaitEvent(EventQuery.streamChunk().stream(close.stream()), LONG);

    assertThat(close.aborted()).isTrue();
    assertThat(close.handshake()).isNull();
    assertThat(chunk.body()).isEqualTo("a");
    assertThat(chunk.handshake()).isNull();
    sent.exceptionally(e -> null).join();
  }

  @Test
  void awaitOrderWaitsForEachQueryInTurn() throws Exception {
    // [CLIENT-91]
    mokksy.stub(HttpStub.Method.POST, pay).reply(204);
    var sent = CompletableFuture.runAsync(() -> {
      http.sendAsync(request(pay, "{}"), HttpResponse.BodyHandlers.ofString()).join();
      http.sendAsync(request(ship, "{}"), HttpResponse.BodyHandlers.ofString()).join();
    }, CompletableFuture.delayedExecutor(100, TimeUnit.MILLISECONDS));

    var events = mokksy.awaitOrder(LONG, EventQuery.request(pay), EventQuery.response().path(pay),
        EventQuery.request(ship));
    sent.join();

    assertThat(events).extracting(Event::type, Event::path)
        .containsExactly(tuple("request", pay), tuple("response", pay), tuple("request", ship));
    assertThatThrownBy(() -> mokksy.awaitOrder(SHORT, EventQuery.request(ship), EventQuery.request(pay)))
        .isInstanceOf(AssertionError.class)
        .hasMessageContaining("No event request " + pay + " after #");
  }

  @Test
  void theQueriesOfAnOrderShareOneTimeout() throws Exception {
    // [CLIENT-91]
    var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    server.createContext("/", exchange -> {
      var body = "[]";
      if (exchange.getRequestURI().getPath().equals("/__mokksy/events/query")) {
        try {
          Thread.sleep(700);
        } catch (InterruptedException e) {
          Thread.currentThread().interrupt();
        }
        body = "[{\"seq\":9,\"exchange\":9,\"type\":\"request\",\"method\":\"POST\",\"path\":\"/p\",\"headers\":{},"
            + "\"timestampMs\":1,\"body\":null}]";
        exchange.getResponseHeaders().add("Mokksy-Journal-Last-Seq", "9");
      }
      var bytes = body.getBytes(StandardCharsets.UTF_8);
      exchange.sendResponseHeaders(200, bytes.length);
      exchange.getResponseBody().write(bytes);
      exchange.close();
    });
    server.start();
    try (var client = MokksyServer.connect("http://127.0.0.1:" + server.getAddress().getPort())) {
      assertThatThrownBy(() -> client.awaitOrder(SHORT, EventQuery.any(), EventQuery.any()))
          .isInstanceOf(AssertionError.class);
    } finally {
      server.stop(0);
    }
  }

  @Test
  void anOrderNotFoundAfterADropIsUnknown() throws Exception {
    // [CLIENT-91]
    var server = eventsServer(new AtomicInteger(3), null);
    try (var client = MokksyServer.connect("http://127.0.0.1:" + server.getAddress().getPort())) {
      assertThatThrownBy(() -> client.awaitOrder(SHORT, EventQuery.any()))
          .isInstanceOf(AssertionError.class)
          .hasMessageContaining("#4 were dropped")
          .hasMessageContaining("result is unknown");
    } finally {
      server.stop(0);
    }
  }

  @Test
  void awaitRequestsWaitsForTheStubToServe() throws Exception {
    // [CLIENT-82]
    var stub = mokksy.register("{\"path\":\"" + pay + "\",\"respond\":{\"kind\":\"raw\"}}");
    var sent = http.sendAsync(request(pay, "{}"), HttpResponse.BodyHandlers.ofString());

    stub.awaitRequests(1, LONG);
    sent.join();

    assertThatThrownBy(() -> stub.awaitRequests(2, SHORT))
        .isInstanceOf(AssertionError.class)
        .hasMessageContaining("served 1 request(s), expected 2");
  }

  @Test
  void awaitEventsCollectsThemAsTheyArrive() throws Exception {
    // [CLIENT-80]
    post(pay, "{\"n\":1}");
    var later = CompletableFuture.runAsync(() -> http.sendAsync(request(pay, "{\"n\":2}"), HttpResponse.BodyHandlers.ofString()).join(),
        CompletableFuture.delayedExecutor(100, TimeUnit.MILLISECONDS));

    assertThat(mokksy.awaitEvents(EventQuery.request(pay), 2)).extracting(e -> e.request().body("/n")).containsExactly("1", "2");
    later.join();

    assertThatThrownBy(() -> mokksy.awaitEvents(EventQuery.request(pay), 3, SHORT))
        .isInstanceOf(AssertionError.class)
        .hasMessageContaining("Found 2 of 3 events request " + pay);
    assertThatThrownBy(() -> mokksy.awaitEvents(EventQuery.request(pay), 0)).isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void whereFiltersWhatTheMatchersCannot() throws Exception {
    // [CLIENT-80, CLIENT-81]
    post(pay, "{\"n\":1}");
    post(pay, "{\"n\":2}");
    var second = EventQuery.request(pay).where(e -> "2".equals(e.request().body("/n")));

    assertThat(mokksy.awaitEvent(second).request().body("/n")).isEqualTo("2");
    mokksy.verifyEvents(second, 1);
    mokksy.verifyNoEvents(EventQuery.request(pay).where(e -> false), SHORT);
    mokksy.verifyOrder(EventQuery.request(pay), second);
    assertThatThrownBy(() -> mokksy.verifyOrder(second, EventQuery.request(pay)))
        .isInstanceOf(AssertionError.class);
  }

  @Test
  void negativeCountsAreRejected() {
    // [CLIENT-81, CLIENT-82]
    var stub = mokksy.register("{\"path\":\"" + pay + "\",\"respond\":{\"kind\":\"raw\"}}");
    assertThatThrownBy(() -> mokksy.verifyEvents(EventQuery.any(), -1)).isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> stub.awaitRequests(-1)).isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> stub.awaitRequests(1, Duration.ofMillis(-1))).isInstanceOf(IllegalArgumentException.class);
    stub.awaitRequests(0);
  }

  @Test
  void aQueryDescribesItsConditions() throws Exception {
    // [CLIENT-80]
    var stub = mokksy.register("{\"path\":\"" + pay + "\",\"respond\":{\"kind\":\"raw\"}}");
    post(pay, "{}");
    var first = mokksy.awaitEvent(EventQuery.any());
    var query = EventQuery.request(pay).stub(stub).after(first).matchContains("/note", "x").where(e -> true);

    assertThat(query).hasToString("request " + pay + " served by " + stub.id() + " after #" + first.seq()
        + " matching {\"path\":\"/note\",\"contains\":\"x\"} with a custom condition");
  }

  @Test
  void anInterruptedWaitStopsAndKeepsTheInterrupt() {
    // [CLIENT-80]
    Thread.currentThread().interrupt();
    try {
      assertThatThrownBy(() -> mokksy.awaitEvent(EventQuery.any(), LONG)).isInstanceOf(IllegalStateException.class);
      assertThat(Thread.currentThread().isInterrupted()).isTrue();
    } finally {
      Thread.interrupted();
    }
  }
}
