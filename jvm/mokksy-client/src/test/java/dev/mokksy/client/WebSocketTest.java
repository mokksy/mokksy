package dev.mokksy.client;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.WebSocket;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class WebSocketTest {
  private static final Duration WAIT = Duration.ofSeconds(5);
  private static final HttpClient http = HttpClient.newHttpClient();

  private final String path = "/ws-" + UUID.randomUUID();
  private MokksyClient mokksy;

  @BeforeEach
  void start() {
    mokksy = Mokksy.shared().scope();
  }

  @AfterEach
  void stop() {
    mokksy.close();
  }

  /** What a client saw: {@code text:…}, {@code binary:…}, {@code close:code reason} or {@code error}. */
  private static final class Client implements WebSocket.Listener {
    private final LinkedBlockingQueue<String> seen = new LinkedBlockingQueue<>();
    private final StringBuilder text = new StringBuilder();
    private final ByteArrayOutputStream binary = new ByteArrayOutputStream();
    private WebSocket socket;
    /** {@link System#nanoTime()} of each text frame. */
    private final List<Long> arrivals = new CopyOnWriteArrayList<>();

    @Override
    public CompletionStage<?> onText(WebSocket ws, CharSequence data, boolean last) {
      text.append(data);
      if (last) {
        arrivals.add(System.nanoTime());
        seen.add("text:" + text);
        text.setLength(0);
      }
      ws.request(1);
      return null;
    }

    @Override
    public CompletionStage<?> onBinary(WebSocket ws, ByteBuffer data, boolean last) {
      var bytes = new byte[data.remaining()];
      data.get(bytes);
      binary.writeBytes(bytes);
      if (last) {
        seen.add("binary:" + new String(binary.toByteArray(), StandardCharsets.UTF_8));
        binary.reset();
      }
      ws.request(1);
      return null;
    }

    @Override
    public CompletionStage<?> onClose(WebSocket ws, int code, String reason) {
      seen.add("close:" + code + " " + reason);
      return null;
    }

    @Override
    public void onError(WebSocket ws, Throwable error) {
      seen.add("error");
    }

    String next() throws InterruptedException {
      var next = seen.poll(WAIT.toMillis(), TimeUnit.MILLISECONDS);
      assertThat(next).as("a frame").isNotNull();
      return next;
    }

    void send(String message) {
      socket.sendText(message, true).join();
    }
  }

  private Client connect() {
    var client = new Client();
    var uri = URI.create(mokksy.baseUrl().replaceFirst("^http", "ws") + path);
    client.socket = http.newWebSocketBuilder().buildAsync(uri, client).join();
    return client;
  }

  @Test
  void openScriptPlaysTextBinaryAndClose() throws Exception {
    // [CLIENT-84]
    var stub = mokksy.webSocket(path).onOpen().reply(new StreamScript()
        .send("hello")
        .sendBytes("raw".getBytes(StandardCharsets.UTF_8))
        .close(4001, "done", Duration.ZERO));

    var client = connect();

    assertThat(client.next()).isEqualTo("text:hello");
    assertThat(client.next()).isEqualTo("binary:raw");
    assertThat(client.next()).isEqualTo("close:4001 done");
    stub.verify(1);
  }

  @Test
  void delayBetweenChunksSpacesTheSteps() throws Exception {
    // [CLIENT-84]
    mokksy.webSocket(path)
        .onOpen().reply(new StreamScript(Duration.ofMillis(200)).send("a").send("b"));

    var client = new Client();
    http.newWebSocketBuilder()
        .buildAsync(URI.create(mokksy.baseUrl().replaceFirst("^http", "ws") + path), client)
        .join();

    assertThat(client.next()).isEqualTo("text:a");
    assertThat(client.next()).isEqualTo("text:b");
    // between the frames, not since connecting; less than the delay, as the first may be delivered late
    assertThat(Duration.ofNanos(client.arrivals.get(1) - client.arrivals.get(0)))
        .isGreaterThanOrEqualTo(Duration.ofMillis(150));
  }

  @Test
  void unexpectedMessagesFailVerification() throws Exception {
    // [CLIENT-87]
    var realtime = mokksy.webSocket(path).onOpen().reply(new StreamScript());
    mokksy.webSocket(path).onMessage().bodyContains("ping").reply(new StreamScript().send("pong"));
    var client = new Client();
    client.socket = http.newWebSocketBuilder()
        .buildAsync(URI.create(mokksy.baseUrl().replaceFirst("^http", "ws") + path), client)
        .join();
    var connection = realtime.awaitConnection(WAIT);
    client.send("ping");
    connection.awaitMessage();
    mokksy.verifyNoUnexpectedMessages();

    client.send("surprise");
    connection.awaitMessage();

    assertThatThrownBy(mokksy::verifyNoUnexpectedMessages)
        .isInstanceOf(AssertionError.class)
        .hasMessageContainingAll("Unexpected messages", "surprise", "ping");
  }

  @Test
  void replyHeaderIsSentWithARefusedHandshake() throws Exception {
    // [CLIENT-84]
    mokksy.webSocket(path).replyHeader("WWW-Authenticate", "Bearer").replyError(401, "no");

    var response = http.send(
        HttpRequest.newBuilder(URI.create(mokksy.baseUrl() + path)).build(),
        HttpResponse.BodyHandlers.discarding());

    assertThat(response.headers().firstValue("WWW-Authenticate")).contains("Bearer");
  }

  @Test
  void replyHeaderChoosesTheSubprotocol() {
    // [CLIENT-84]
    mokksy.webSocket(path).replyHeader("Sec-WebSocket-Protocol", "realtime").onOpen().reply(new StreamScript());

    var socket = http.newWebSocketBuilder()
        .subprotocols("realtime")
        .buildAsync(URI.create(mokksy.baseUrl().replaceFirst("^http", "ws") + path), new Client())
        .join();

    assertThat(socket.getSubprotocol()).isEqualTo("realtime");
    socket.abort();
  }

  @Test
  void messageStubAnswersMatchingMessagesOnceAndIsVerified() throws Exception {
    // [CLIENT-84, SRV-171, SRV-176]
    mokksy.webSocket(path).onOpen().reply(new StreamScript());
    var first = mokksy.webSocket(path).onMessage().body("/type", "ping").once()
        .reply(new StreamScript().send("first"));
    var rest = mokksy.webSocket(path).onMessage().body("/type", "ping")
        .reply(new StreamScript().send("again").close(Duration.ZERO));
    var client = connect();

    client.send("{\"type\":\"ping\",\"n\":1}");
    assertThat(client.next()).isEqualTo("text:first");
    client.send("{\"type\":\"ping\",\"n\":2}");
    assertThat(client.next()).isEqualTo("text:again");
    assertThat(client.next()).startsWith("close:1005");

    first.verify(1);
    rest.awaitRequests(1);
    assertThat(rest.requests()).singleElement().satisfies(r -> assertThat(r.body("/n")).isEqualTo("2"));
  }

  @Test
  void verificationFailureListsTheMessagesThatCameClose() {
    // [CLIENT-34, SRV-143]
    var realtime = mokksy.webSocket(path).onOpen().reply(new StreamScript());
    var stub = mokksy.webSocket(path).onMessage().bodyContains("ping").reply(new StreamScript().send("pong"));
    var client = connect();

    client.send("pang");
    realtime.awaitConnection(WAIT).awaitMessage();

    assertThatThrownBy(() -> stub.verify(1))
        .isInstanceOf(AssertionError.class)
        .hasMessageContaining("Unmatched requests that came closest")
        .hasMessageContaining("ping");
  }

  @Test
  void connectionSendsAndAwaitsMessagesInOrder() throws Exception {
    // [CLIENT-80, CLIENT-85, CLIENT-86]
    var realtime = mokksy.webSocket(path).onOpen().reply(new StreamScript());
    var client = connect();
    client.send("{\"n\":1}");
    client.socket.sendBinary(ByteBuffer.wrap(new byte[] {0, -1}), true).join();
    var connection = realtime.awaitConnection(WAIT);

    RecordedRequest text = connection.awaitMessage(WAIT);
    assertThat(text.body("/n")).isEqualTo("1");
    assertThat(text.binary()).isFalse();
    var binary = connection.awaitMessageEvent();
    assertThat(binary.bodyBytes()).containsExactly(0, -1);
    assertThat(binary.binary()).isTrue();
    assertThat(binary.handshake().path()).isEqualTo(binary.path());
    assertThat(binary.stream()).isEqualTo(connection.id());
    // the handshake request and `open` have no frame
    assertThat(mokksy.events(EventQuery.any())).extracting(Event::binary).containsExactly(null, null, false, true);
    assertThatThrownBy(() -> connection.awaitMessage(Duration.ofMillis(100)))
        .isInstanceOf(AssertionError.class)
        .hasMessageContaining("exchange=#" + binary.exchange() + " stream=" + connection.id());

    connection.send("hi").sendBytes("raw".getBytes(StandardCharsets.UTF_8)).close(4002, "bye");
    assertThat(client.next()).isEqualTo("text:hi");
    assertThat(client.next()).isEqualTo("binary:raw");
    assertThat(client.next()).isEqualTo("close:4002 bye");
    assertThatThrownBy(() -> connection.send("late")).isInstanceOf(IllegalStateException.class);
  }

  @Test
  void eachOpenConnectionIsHandedOutOnceOldestFirst() throws Exception {
    // [CLIENT-85]
    var realtime = mokksy.webSocket(path).onOpen().reply(new StreamScript());
    var older = connect();
    var newer = connect();
    older.send("older");
    newer.send("newer");

    var first = realtime.awaitConnection(WAIT);

    var second = realtime.awaitConnection(WAIT);

    assertThat(first.awaitMessage().body()).isEqualTo("older");
    assertThat(second.awaitMessage().body()).isEqualTo("newer");
    assertThatThrownBy(() -> realtime.awaitConnection(Duration.ofMillis(100)))
        .isInstanceOf(IllegalStateException.class);
  }

  @Test
  void connectionClosesAndAborts() throws Exception {
    // [CLIENT-85]
    var realtime = mokksy.webSocket(path).onOpen().reply(new StreamScript());

    var closed = connect();
    realtime.awaitConnection(WAIT).close();
    assertThat(closed.next()).startsWith("close:1005");

    var aborted = connect();
    realtime.awaitConnection(WAIT).abort();
    // 1006: dropped without a close frame
    assertThat(aborted.next()).isIn("close:1006 ", "error");
  }

  @Test
  void awaitingAConnectionIgnoresOtherStubsAndTimesOut() {
    // [CLIENT-85, CLIENT-62]
    var stream = mokksy.stream(path).replyLive();
    var realtime = mokksy.webSocket(path).onOpen().reply(new StreamScript());
    http.sendAsync(HttpRequest.newBuilder(URI.create(mokksy.baseUrl() + path)).POST(HttpRequest.BodyPublishers.noBody()).build(),
        HttpResponse.BodyHandlers.discarding());
    var live = stream.awaitConnection(WAIT);
    assertThatThrownBy(() -> realtime.awaitConnection(Duration.ofMillis(200)))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("No connection of stub " + realtime.id());
    live.close();
  }

  @Test
  void httpOnlyFeaturesFail() {
    // [CLIENT-84]
    var error = new StreamScript().error("boom", Duration.ZERO);

    assertThatThrownBy(() -> mokksy.webSocket(path).onOpen().reply(error))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("no WebSocket form");
    assertThatThrownBy(() -> mokksy.webSocket(path).onMessage().reply(error))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("no WebSocket form");
  }
}
