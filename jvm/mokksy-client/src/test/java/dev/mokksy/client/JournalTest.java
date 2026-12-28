package dev.mokksy.client;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import org.assertj.core.api.SoftAssertions;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class JournalTest {
  static final HttpClient http = HttpClient.newHttpClient();
  static final String BODY = """
      {"model":"gpt-6-luna","n":5,"t":1.5,"big":3000000000,"none":null,"a/b":1,"m~n":2,
       "messages":[{"role":"user","content":"hi"}]}""";

  record Message(String role, String content) {}

  record Strict(String role, String name) {
    Strict {
      Objects.requireNonNull(name, "name");
    }
  }

  enum Role { assistant }

  MokksyServer mokksy;
  String path;

  @BeforeEach
  void start() {
    mokksy = MokksyServer.shared().scope();
    path = "/journal-" + UUID.randomUUID();
  }

  @AfterEach
  void stop() {
    mokksy.close();
  }

  private int post(String target, String body, String... headers) throws Exception {
    var request = HttpRequest.newBuilder(URI.create(mokksy.baseUrl() + target)).POST(HttpRequest.BodyPublishers.ofString(body));
    if (headers.length > 0) request.headers(headers);
    return http.send(request.build(), HttpResponse.BodyHandlers.discarding()).statusCode();
  }

  private int get(String target) throws Exception {
    return http.send(HttpRequest.newBuilder(URI.create(mokksy.baseUrl() + target)).build(), HttpResponse.BodyHandlers.discarding())
        .statusCode();
  }

  @Test
  void aJournalEntryHasTypedFields() throws Exception {
    // [CLIENT-35, CLIENT-31]
    var stub = mokksy.stub(HttpStub.Method.POST, path).reply("ok");
    post(path + "?a=1&b=2", BODY, "x-test", "yes", "content-type", "application/json");

    var requests = stub.requests();

    assertThat(requests).hasSize(1);
    var request = requests.get(0);
    SoftAssertions.assertSoftly(s -> {
      s.assertThat(request.method()).isEqualTo("POST");
      s.assertThat(request.path()).isEqualTo(path);
      s.assertThat(request.query()).isEqualTo("a=1&b=2");
      s.assertThat(request.headers()).containsEntry("x-test", "yes");
      s.assertThat(request.scope()).isNotNull();
      s.assertThat(mokksy.baseUrl()).endsWith("/" + request.scope());
      s.assertThat(request.matchedStub()).isEqualTo(stub.id());
      s.assertThat(request.closestStub()).isNull();
      s.assertThat(request.receivedAtMs()).isPositive();
    });
    assertThat(mokksy.requests()).extracting(RecordedRequest::matchedStub).containsExactly(stub.id());
  }

  @Test
  void bodyReadsJsonPointersAsText() throws Exception {
    // [CLIENT-35]
    var stub = mokksy.stub(HttpStub.Method.POST, path).reply("ok");
    post(path, BODY, "content-type", "application/json");
    var request = stub.requests().get(0);

    var json = new ObjectMapper();
    assertThat(json.readTree(request.body("/messages/0"))).isEqualTo(json.readTree("{\"role\":\"user\",\"content\":\"hi\"}"));
    assertThat(json.readTree(request.body())).isEqualTo(json.readTree(BODY));
    SoftAssertions.assertSoftly(s -> {
      s.assertThat(request.body("/model")).isEqualTo("gpt-6-luna");
      s.assertThat(request.body("/n")).isEqualTo("5");
      s.assertThat(request.body("/messages/0/content")).isEqualTo("hi");
      s.assertThat(request.body("/a~1b")).isEqualTo("1");
      s.assertThat(request.body("/m~0n")).isEqualTo("2");
      s.assertThat(request.body("")).isEqualTo(request.body());
      s.assertThat(request.body(String.class)).isEqualTo(request.body());
      s.assertThat(request.body("/model", String.class)).isEqualTo("gpt-6-luna");
    });
  }

  @Test
  void bodyGivesNullForNoValue() throws Exception {
    // [CLIENT-35]
    var stub = mokksy.stub(HttpStub.Method.POST, path).reply("ok");
    post(path, BODY, "content-type", "application/json");
    var request = stub.requests().get(0);

    SoftAssertions.assertSoftly(s -> {
      s.assertThat(request.body("/none")).isNull();
      s.assertThat(request.body("/none", Map.class)).isNull();
      s.assertThat(request.body("/missing")).isNull();
      s.assertThat(request.body("/missing", Integer.class)).isNull();
      s.assertThat(request.body("/messages/1")).isNull();
      s.assertThat(request.body("/messages/01")).isNull();
      s.assertThat(request.body("/messages/-")).isNull();
      s.assertThat(request.body("/m~2n")).isNull();
      s.assertThat(request.body("/model/x")).isNull();
    });
    assertThatThrownBy(() -> request.body("model")).isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> request.body("model", String.class)).isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void aRequestWithoutBodyHasNoBody() throws Exception {
    // [CLIENT-35]
    var stub = mokksy.stub(HttpStub.Method.GET, path).reply("ok");
    get(path);
    var request = stub.requests().get(0);

    assertThat(request.body()).isNull();
    assertThat(request.body("/model")).isNull();
    assertThat(request.body(Map.class)).isNull();
  }

  @Test
  void bodyConvertsToTypes() throws Exception {
    // [CLIENT-35]
    var stub = mokksy.stub(HttpStub.Method.POST, path).reply("ok");
    post(path, BODY, "content-type", "application/json");
    var request = stub.requests().get(0);

    SoftAssertions.assertSoftly(s -> {
      s.assertThat(request.body("/n", Integer.class)).isEqualTo(5);
      s.assertThat(request.body("/n", int.class)).isEqualTo(5);
      s.assertThat(request.body("/messages/0/role", Role.class)).as("Gson gives null for an unknown enum constant").isNull();
      s.assertThat(request.body("/big", Long.class)).isEqualTo(3_000_000_000L);
      s.assertThat(request.body("/t", Double.class)).isEqualTo(1.5);
      s.assertThat(request.body(Map.class)).containsEntry("n", 5L).containsEntry("t", 1.5);
      s.assertThat(request.body("/messages/0", Message.class)).isEqualTo(new Message("user", "hi"));
      s.assertThat(request.body("/messages", Message[].class)).containsExactly(new Message("user", "hi"));
    });
    assertThatThrownBy(() -> request.body("/t", Integer.class)).isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> request.body("/big", Integer.class)).isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> request.body("/messages", Integer.class)).isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> request.body("/messages/0", Strict.class)).isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void anUnmatchedRequestNamesItsClosestStub() throws Exception {
    // [CLIENT-35]
    var stub = mokksy.stub(HttpStub.Method.POST, path).header("x-need", "yes").reply("ok");
    assertThat(post(path, "{}")).isEqualTo(404);

    var unmatched = mokksy.unmatchedRequests();

    assertThat(unmatched).hasSize(1);
    var request = unmatched.get(0);
    assertThat(request.matchedStub()).isNull();
    assertThat(request.closestStub()).isNotNull();
    assertThat(request.closestStub().id()).isEqualTo(stub.id());
    assertThat(request.closestStub().name()).isNull();
    assertThat(request.closestStub().failed()).isNotEmpty();
  }

  @Test
  void verifyNoUnexpectedRequestsListsTheMissesWithTheirFailedConditions() throws Exception {
    // [CLIENT-40, CLIENT-35]
    var name = "needs-header-" + UUID.randomUUID();
    var stub = mokksy.register("{\"name\":\"" + name + "\",\"method\":\"POST\",\"path\":\"" + path
        + "\",\"headers\":{\"x-need\":\"yes\"},\"respond\":{\"kind\":\"raw\",\"body\":\"ok\"}}");
    assertThat(post(path + "?q=1", "{}")).isEqualTo(404);

    var closest = mokksy.unmatchedRequests().get(0).closestStub();
    assertThat(closest).isNotNull();
    assertThat(closest.id()).isEqualTo(stub.id());
    assertThat(closest.name()).isEqualTo(name);
    assertThatThrownBy(mokksy::verifyNoUnexpectedRequests)
        .isInstanceOf(AssertionError.class)
        .hasMessage("Unexpected requests:\n  POST " + path + "?q=1\n    - " + String.join("\n    - ", closest.failed()));
  }

  @Test
  void verifyPassesOnTheExactCount() throws Exception {
    // [CLIENT-34]
    var stub = mokksy.stub(HttpStub.Method.GET, path).reply("ok");
    stub.verify(0);
    get(path);
    get(path);

    stub.verify(2);
  }

  @Test
  void verifyCountsAConsumedOnceStub() throws Exception {
    // [CLIENT-34]
    var stub = mokksy.stub(HttpStub.Method.GET, path).once().reply("ok");
    assertThat(get(path)).isEqualTo(200);
    assertThat(get(path)).isEqualTo(404);

    stub.verify(1);
  }

  @Test
  void verifyListsTheNearMissesOnAMismatch() throws Exception {
    // [CLIENT-34]
    var stub = mokksy.stub(HttpStub.Method.POST, path).header("x-need", "yes").reply("ok");
    post(path + "?q=1", "{}");

    assertThatThrownBy(() -> stub.verify(1))
        .isInstanceOf(AssertionError.class)
        .hasMessageContaining("served 0 request(s), expected 1")
        .hasMessageContaining("Unmatched requests that came closest:\n  POST " + path + "?q=1\n    - ");
  }

  @Test
  void verifyReportsWhenNoRequestCameClose() throws Exception {
    // [CLIENT-34]
    var stub = mokksy.stub(HttpStub.Method.GET, path).reply("ok");
    get(path);

    assertThatThrownBy(() -> stub.verify(2))
        .isInstanceOf(AssertionError.class)
        .hasMessageContaining("Stub " + stub.id() + " served 1 request(s), expected 2")
        .hasMessageContaining("no unmatched request came close to this stub");
  }

  @Test
  void verifyRejectsANegativeCount() {
    // [CLIENT-34]
    var stub = mokksy.stub(HttpStub.Method.GET, path).reply("ok");

    assertThatThrownBy(() -> stub.verify(-1)).isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void registerReturnsAStubThatCanBeVerified() throws Exception {
    // [CLIENT-22, CLIENT-34]
    var name = "ping-" + UUID.randomUUID();
    var stub = mokksy.register("{\"name\":\"" + name + "\",\"method\":\"GET\",\"path\":\"" + path
        + "\",\"respond\":{\"kind\":\"raw\",\"body\":\"pong\"}}");
    get(path);

    stub.verify(1);
    assertThat(stub.requests()).extracting(RecordedRequest::path).containsExactly(path);
    assertThatThrownBy(() -> stub.verify(0)).hasMessageContaining(stub.id() + " (" + name + ")");
    assertThat(stub.remove()).isTrue();
  }

  @Test
  void agentCardReturnsAStubThatCanBeVerified() throws Exception {
    // [CLIENT-22, CLIENT-25]
    var card = mokksy.agentCard(path, "{\"name\":\"Test agent\"}");
    get(path + "/.well-known/agent-card.json");

    card.verify(1);
  }

  @Test
  void journalReadsFailWhenTheServerRefuses() throws Exception {
    // [CLIENT-35]
    var refusing = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    refusing.createContext("/", exchange -> {
      var ok = exchange.getRequestURI().getPath().equals("/__mokksy/health");
      exchange.sendResponseHeaders(ok ? 200 : 500, -1);
      exchange.close();
    });
    refusing.start();
    try (var client = MokksyServer.connect("http://127.0.0.1:" + refusing.getAddress().getPort())) {
      assertThatThrownBy(client::requests).isInstanceOf(IllegalStateException.class).hasMessageContaining("500");
      assertThatThrownBy(client::unmatchedRequests).isInstanceOf(IllegalStateException.class).hasMessageContaining("500");
      assertThatThrownBy(new RegisteredStub(client, "gone", null)::requests).isInstanceOf(IllegalStateException.class);
    } finally {
      refusing.stop(0);
    }
  }
}
